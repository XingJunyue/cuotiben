package app.cuotiben.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.5.0：讲题助手的「渠道」——一个 OpenAI 兼容接口（地址 + 密钥 + 若干模型）。
 * 现在只有用户自己加的「自定义」渠道；以后接入官方渠道时 [kind] 换一种，列表照样能显示。
 * 密钥不在这里，存在加密设置里（按渠道 id）。
 *
 * [vision] / [tools]：null = 还没测过（按「能」处理，失败时自动退回）；[ok] = 最近一次测试连接的结果。
 */
data class AiChannel(
    val id: String,
    val name: String,
    val baseUrl: String,
    val models: List<String> = emptyList(),
    val enabled: List<String> = emptyList(),
    val vision: Boolean? = null,
    val tools: Boolean? = null,
    val ok: Boolean? = null,
    val latencyMs: Long = 0,
    val error: String = "",
    val kind: String = KIND_CUSTOM,
) {
    companion object {
        const val KIND_CUSTOM = "custom"
    }

    /** 首字母圆标上的字。 */
    val initial: String get() = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val usableModels: List<String> get() = enabled.filter { it.isNotBlank() }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("baseUrl", baseUrl)
        .put("models", JSONArray(models)).put("enabled", JSONArray(enabled))
        .put("vision", vision ?: JSONObject.NULL).put("tools", tools ?: JSONObject.NULL).put("ok", ok ?: JSONObject.NULL)
        .put("latencyMs", latencyMs).put("error", error).put("kind", kind)
}

object AiChannels {
    /** 常用的 OpenAI 兼容地址（快捷填写）。 */
    val presets: List<Pair<String, String>> = listOf(
        "DeepSeek" to "https://api.deepseek.com/v1",
        "通义千问" to "https://dashscope.aliyuncs.com/compatible-mode/v1",
        "Kimi" to "https://api.moonshot.cn/v1",
        "智谱" to "https://open.bigmodel.cn/api/paas/v4",
        "硅基流动" to "https://api.siliconflow.cn/v1",
        "火山方舟" to "https://ark.cn-beijing.volces.com/api/v3",
        "OpenRouter" to "https://openrouter.ai/api/v1",
    )

    fun presetName(url: String): String? = presets.firstOrNull { it.second.trimEnd('/') == url.trim().trimEnd('/') }?.first

    fun decode(s: String): List<AiChannel> = runCatching {
        val a = JSONArray(s)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            fun list(k: String) = o.optJSONArray(k)?.let { x -> (0 until x.length()).map { x.optString(it) }.filter { it.isNotBlank() } } ?: emptyList()
            fun bool(k: String): Boolean? = if (!o.has(k) || o.isNull(k)) null else o.optBoolean(k)
            AiChannel(
                id = o.optString("id").ifEmpty { return@mapNotNull null },
                name = o.optString("name"), baseUrl = o.optString("baseUrl"),
                models = list("models"), enabled = list("enabled"),
                vision = bool("vision"), tools = bool("tools"), ok = bool("ok"),
                latencyMs = o.optLong("latencyMs"), error = o.optString("error"),
                kind = o.optString("kind").ifEmpty { AiChannel.KIND_CUSTOM },
            )
        }
    }.getOrDefault(emptyList())

    fun encode(l: List<AiChannel>): String = JSONArray().apply { l.forEach { put(it.toJson()) } }.toString()

    /** 模型选择存成「渠道 id|模型名」。 */
    fun ref(channelId: String, model: String) = "$channelId|$model"
    fun parseRef(r: String): Pair<String, String>? = r.indexOf('|').takeIf { it > 0 }?.let { r.substring(0, it) to r.substring(it + 1) }?.takeIf { it.second.isNotBlank() }

    /** 默认名字：预设名，或地址里的主机名。 */
    fun guessName(url: String): String = presetName(url)
        ?: runCatching { java.net.URI(url.trim()).host?.removePrefix("api.")?.substringBefore('.') }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: "自定义"
}
