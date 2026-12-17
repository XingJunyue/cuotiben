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

/** OpenAI 兼容接口（/chat/completions）。密钥只放在请求头里，从不写日志。 */
class AiClient(private val baseUrl: String, private val key: String, private val model: String) {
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

    fun stream(system: String, user: String, imageB64: String? = null): Flow<String> =
        streamChat(JSONArray().put(msg("system", system)).put(msg("user", userContent(user, listOfNotNull(imageB64)))))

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
