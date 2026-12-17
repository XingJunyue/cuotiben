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

    private fun body(system: String, user: String, imageB64: String?, stream: Boolean): String {
        val content: Any = if (imageB64 == null) user else JSONArray()
            .put(JSONObject().put("type", "text").put("text", user))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageB64")))
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", content))
        return JSONObject().put("model", model).put("messages", msgs).put("stream", stream).put("temperature", 0.4).toString()
    }

    private fun req(b: String) = Request.Builder().url("$baseUrl/chat/completions")
        .header("Authorization", "Bearer $key").header("Accept", "text/event-stream, application/json")
        .post(b.toRequestBody(json)).build()

    fun stream(system: String, user: String, imageB64: String? = null): Flow<String> = flow {
        Http.client.newCall(req(body(system, user, imageB64, true))).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code, (r.body?.string() ?: "").take(400))
            val src = r.body!!.source()
            while (!src.exhausted()) {
                val line = src.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val o = runCatching { JSONObject(data) }.getOrNull() ?: continue
                val ch = o.optJSONArray("choices")?.optJSONObject(0) ?: continue
                val piece = ch.optJSONObject("delta")?.optString("content", "") ?: ch.optJSONObject("message")?.optString("content", "") ?: ""
                if (piece.isNotEmpty() && piece != "null") emit(piece)
            }
        }
    }.flowOn(Dispatchers.IO)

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
