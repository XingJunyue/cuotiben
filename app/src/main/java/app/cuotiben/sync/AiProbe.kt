package app.cuotiben.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** 0.5.0 渠道设置页：获取模型列表、测试连接、探测能不能看图 / 调用工具。密钥只放在请求头里。 */
open class AiProbe(private val baseUrl: String, private val key: String, private val client: OkHttpClient = Http.client.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()) {
    /** 一次测试：[ok]、用时、出错原因（给人看的）、[rejected] = 服务端明确拒绝了这个能力（400 一类）。 */
    data class Result(val ok: Boolean, val latencyMs: Long, val error: String = "", val rejected: Boolean = false)

    companion object {
        private val JSON = "application/json; charset=UTF-8".toMediaType()

        /** /models 的返回 → 模型名（按名字排序，去重）。 */
        fun parseModels(body: String): List<String> {
            val t = body.trim()
            val arr = if (t.startsWith("[")) JSONArray(t) else JSONObject(t).let { it.optJSONArray("data") ?: it.optJSONArray("models") ?: JSONArray() }
            return (0 until arr.length()).mapNotNull { i ->
                when (val x = arr.opt(i)) {
                    is JSONObject -> x.optString("id").ifEmpty { x.optString("name") }.takeIf { it.isNotBlank() }
                    is String -> x.takeIf { it.isNotBlank() }
                    else -> null
                }
            }.distinct().sorted()
        }

        /** 服务端返回的出错信息（error.message / message），截短。 */
        fun serverMessage(body: String): String = runCatching {
            val o = JSONObject(body)
            (o.optJSONObject("error")?.optString("message") ?: o.optString("message")).orEmpty()
        }.getOrDefault("").trim().take(60)

        fun friendly(code: Int, body: String): String {
            val m = serverMessage(body)
            val base = when (code) {
                400 -> "请求被拒绝（400）"
                401 -> "密钥不对（401）"
                402 -> "余额不足（402）"
                403 -> "没有权限（403）"
                404 -> "地址或模型名不对（404）"
                429 -> "太频繁或额度用完了（429）"
                in 500..599 -> "服务暂时不可用（$code）"
                else -> "请求失败（$code）"
            }
            return if (m.isNotEmpty()) "$base：$m" else base
        }

        fun friendly(e: Throwable): String = when (e) {
            is java.net.UnknownHostException -> "连不上这个地址（域名解析失败）"
            is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "连接超时"
            is javax.net.ssl.SSLException -> "安全连接失败（证书问题）"
            is java.net.ConnectException -> "连不上服务器"
            is IllegalArgumentException -> "地址格式不对"
            else -> "出错了：" + (e.message ?: e.javaClass.simpleName).take(40)
        }

        /** 400 一类里，说明「不支持这个能力」的关键词。 */
        fun looksUnsupported(body: String, words: List<String>): Boolean = words.any { body.contains(it, ignoreCase = true) }
    }

    private fun url(path: String) = baseUrl.trim().trimEnd('/') + path

    open fun listModels(): List<String> {
        val req = Request.Builder().url(url("/models")).header("Authorization", "Bearer $key").get().build()
        client.newCall(req).execute().use { r ->
            val b = r.body?.string() ?: ""
            if (!r.isSuccessful) throw CloudError(friendly(r.code, b))
            return parseModels(b)
        }
    }

    /** 发一条很短的对话。[tools] = 带一个空工具；[imageB64] = 附一张图（JPEG）。 */
    open fun ping(model: String, tools: Boolean = false, imageB64: String? = null): Result {
        val content: Any = if (imageB64 == null) "ping，请只回 ok" else AiClient.userContent("这张图大致是什么颜色？只回一个词。", listOf(imageB64))
        val body = JSONObject().put("model", model).put("stream", false).put("max_tokens", 16)
            .put("messages", JSONArray().put(AiClient.msg("user", content)))
        if (tools) body.put("tools", JSONArray().put(JSONObject().put("type", "function").put("function",
            JSONObject().put("name", "noop").put("description", "不做任何事").put("parameters", JSONObject().put("type", "object").put("properties", JSONObject())))))
        val req = Request.Builder().url(url("/chat/completions")).header("Authorization", "Bearer $key").post(body.toString().toRequestBody(JSON)).build()
        val t0 = System.nanoTime()
        return try {
            client.newCall(req).execute().use { r ->
                val b = r.body?.string() ?: ""
                val ms = (System.nanoTime() - t0) / 1_000_000
                if (r.isSuccessful) Result(true, ms)
                else {
                    val words = if (tools) listOf("tool", "function") else if (imageB64 != null) listOf("image", "vision", "multimodal", "multi-modal", "图片", "图像") else emptyList()
                    Result(false, ms, friendly(r.code, b), rejected = r.code in 400..422 && looksUnsupported(b, words))
                }
            }
        } catch (e: Exception) {
            Result(false, (System.nanoTime() - t0) / 1_000_000, friendly(e))
        }
    }
}
