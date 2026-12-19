package app.cuotiben.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** 模型要调用的一个工具（OpenAI tool_calls）。[args] 为 JSON 字符串。 */
data class ToolCall(val id: String, val name: String, val args: String)

/** 一轮回答：文字 + 要调用的工具（没有工具调用时为空）。 */
data class AiTurn(val content: String, val toolCalls: List<ToolCall>)

/** 助手的一轮对话（测试里换成假的）。[tools] 为 null = 普通聊天，不带工具。[onText] 收到每段文字时调用。 */
interface ChatModel {
    suspend fun turn(messages: JSONArray, tools: JSONArray?, onText: (String) -> Unit): AiTurn
}

/**
 * 把流式（SSE 的 delta）或整段 JSON（message）里的文字和 tool_calls 攒起来。
 * 工具调用按 index 拼接参数片段；没给 index 的（个别服务一次给全）按 id 归并或当作新的一个。
 */
class TurnAccumulator {
    val text = StringBuilder()
    private class Acc(var id: String, var name: String, val args: StringBuilder = StringBuilder())
    private val calls = sortedMapOf<Int, Acc>()

    /** 喂一个 JSON 对象，返回其中的文字片段（可能为空）。 */
    fun feed(o: JSONObject): String {
        val ch = o.optJSONArray("choices")?.optJSONObject(0) ?: return ""
        val d = ch.optJSONObject("delta") ?: ch.optJSONObject("message") ?: return ""
        val piece = if (d.isNull("content")) "" else d.optString("content", "")
        text.append(piece)
        val tcs = d.optJSONArray("tool_calls")
        if (tcs != null) for (i in 0 until tcs.length()) {
            val tc = tcs.optJSONObject(i) ?: continue
            val id = if (tc.isNull("id")) "" else tc.optString("id", "")
            val idx = when {
                tc.has("index") && !tc.isNull("index") -> tc.optInt("index")
                id.isNotEmpty() && calls.entries.any { it.value.id == id } -> calls.entries.first { it.value.id == id }.key
                else -> (calls.keys.maxOrNull() ?: -1) + 1
            }
            val acc = calls.getOrPut(idx) { Acc("", "") }
            if (id.isNotEmpty()) acc.id = id
            val fn = tc.optJSONObject("function") ?: continue
            val name = if (fn.isNull("name")) "" else fn.optString("name", "")
            if (name.isNotEmpty()) acc.name = name
            when (val a = fn.opt("arguments")) {
                is String -> acc.args.append(a)
                is JSONObject -> acc.args.append(a.toString())
                else -> {}
            }
        }
        return piece
    }

    /** 喂一行（SSE 的 data: 行、按行返回的 JSON）；返回文字片段，[DONE] 返回 null。 */
    fun feedLine(line: String): String? {
        val t = line.trim()
        if (t.startsWith("{")) return runCatching { JSONObject(t) }.getOrNull()?.let { feed(it) } ?: ""
        if (!t.startsWith("data:")) return ""
        val data = t.removePrefix("data:").trim()
        if (data == "[DONE]") return null
        return runCatching { JSONObject(data) }.getOrNull()?.let { feed(it) } ?: ""
    }

    fun result(): AiTurn = AiTurn(text.toString(), calls.entries.filter { it.value.name.isNotEmpty() }.map { (i, a) ->
        ToolCall(a.id.ifEmpty { "call_$i" }, a.name, a.args.toString().ifBlank { "{}" })
    })
}

/** OpenAI 兼容接口（/chat/completions）。密钥只放在请求头里，从不写日志。 */
class AiClient(private val baseUrl: String, private val key: String, private val model: String) : ChatModel {
    private val json = "application/json; charset=UTF-8".toMediaType()

    companion object {
        /** 一条用户消息：纯文字，或文字 + 若干张 JPEG（base64）。 */
        fun userContent(text: String, imagesB64: List<String>): Any = if (imagesB64.isEmpty()) text else JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", text))
            imagesB64.forEach { put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$it"))) }
        }

        fun msg(role: String, content: Any): JSONObject = JSONObject().put("role", role).put("content", content)

        /** 从一行 SSE（data: {...}）或一整段 JSON 里取出文字片段。 */
        fun pieceOf(o: JSONObject): String {
            val ch = o.optJSONArray("choices")?.optJSONObject(0) ?: return ""
            val d = ch.optJSONObject("delta") ?: ch.optJSONObject("message") ?: return ""
            if (d.isNull("content")) return ""
            return d.optString("content", "")
        }
    }

    private fun body(messages: JSONArray, stream: Boolean): String =
        JSONObject().put("model", model).put("messages", messages).put("stream", stream).put("temperature", 0.4).toString()

    private fun body(messages: JSONArray, tools: JSONArray?, stream: Boolean): String {
        val o = JSONObject().put("model", model).put("messages", messages).put("stream", stream).put("temperature", 0.4)
        if (tools != null && tools.length() > 0) o.put("tools", tools)
        return o.toString()
    }

    private fun body(system: String, user: String, imageB64: String?, stream: Boolean): String =
        body(JSONArray().put(msg("system", system)).put(msg("user", userContent(user, listOfNotNull(imageB64)))), stream)

    private fun req(b: String) = Request.Builder().url("$baseUrl/chat/completions")
        .header("Authorization", "Bearer $key").header("Accept", "text/event-stream, application/json")
        .post(b.toRequestBody(json)).build()

    /** 流式对话；接口不支持流式（直接回一整段 JSON）时整段返回一次。 */
    fun streamChat(messages: JSONArray): Flow<String> = flow {
        Http.client.newCall(req(body(messages, true))).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code, (r.body?.string() ?: "").take(400))
            val ct = r.header("Content-Type") ?: ""
            val src = r.body!!.source()
            if (ct.contains("application/json")) {
                val p = pieceOf(JSONObject(src.readUtf8()))
                if (p.isNotEmpty()) emit(p)
                return@use
            }
            while (!src.exhausted()) {
                val line = src.readUtf8Line() ?: break
                if (line.startsWith("{")) { // 个别服务忽略 stream，按行返回 JSON
                    runCatching { JSONObject(line) }.getOrNull()?.let { val p = pieceOf(it); if (p.isNotEmpty()) emit(p) }
                    continue
                }
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val o = runCatching { JSONObject(data) }.getOrNull() ?: continue
                val p = pieceOf(o)
                if (p.isNotEmpty()) emit(p)
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 一轮带工具的对话（流式）：文字边收边回调 [onText]，tool_calls 的片段攒齐后一起返回。
     * 接口不支持流式、直接回整段 JSON 时同样能读出文字和 tool_calls。
     */
    override suspend fun turn(messages: JSONArray, tools: JSONArray?, onText: (String) -> Unit): AiTurn = withContext(Dispatchers.IO) {
        Http.client.newCall(req(body(messages, tools, true))).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code, (r.body?.string() ?: "").take(400))
            val ct = r.header("Content-Type") ?: ""
            val src = r.body!!.source()
            val acc = TurnAccumulator()
            if (ct.contains("application/json")) {
                val p = acc.feed(JSONObject(src.readUtf8()))
                if (p.isNotEmpty()) onText(p)
            } else {
                while (!src.exhausted()) {
                    val line = src.readUtf8Line() ?: break
                    val p = acc.feedLine(line) ?: break
                    if (p.isNotEmpty()) onText(p)
                }
            }
            acc.result()
        }
    }

    fun stream(system: String, user: String, imageB64: String? = null): Flow<String> =
        streamChat(JSONArray().put(msg("system", system)).put(msg("user", userContent(user, listOfNotNull(imageB64)))))

    /** 同 [complete]，附多张图（按顺序）。 */
    suspend fun complete(system: String, user: String, imagesB64: List<String>, timeoutMs: Long? = null): String = withContext(Dispatchers.IO) {
        val client = if (timeoutMs == null) Http.client else Http.client.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        val b = body(JSONArray().put(msg("system", system)).put(msg("user", userContent(user, imagesB64))), false)
        client.newCall(req(b)).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw HttpError(r.code, s.take(400))
            JSONObject(s).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
        }
    }

    /** [timeoutMs] 不为空时整次请求（连接 + 上传 + 等回答）最多这么久，超时抛 IOException。 */
    suspend fun complete(system: String, user: String, imageB64: String? = null, timeoutMs: Long? = null): String = withContext(Dispatchers.IO) {
        val client = if (timeoutMs == null) Http.client else Http.client.newBuilder().callTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        client.newCall(req(body(system, user, imageB64, false))).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw HttpError(r.code, s.take(400))
            JSONObject(s).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
        }
    }
}
