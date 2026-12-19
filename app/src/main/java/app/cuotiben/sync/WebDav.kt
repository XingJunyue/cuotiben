package app.cuotiben.sync

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 任意 WebDAV（坚果云、Nextcloud、群晖……）：数据放在 [baseUrl] 下的 [folder] 文件夹里，
 * 一层平铺（`q_<id>@<时间>.json`、`img_<key>.jpg` …）。账号密码只放在 Authorization 头里。
 */
class WebDavFolder(
    baseUrl: String, user: String, password: String,
    private val folder: String = DEFAULT_FOLDER,
    private val client: OkHttpClient = Http.client,
) : FolderStore {
    companion object {
        const val JIANGUOYUN = "https://dav.jianguoyun.com/dav/"
        const val DEFAULT_FOLDER = "错题本"
        private val HREF = Regex("<(?:[A-Za-z0-9_-]+:)?href[^>]*>([^<]*)</(?:[A-Za-z0-9_-]+:)?href>", RegexOption.IGNORE_CASE)
        private const val PROPFIND_BODY = "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getlastmodified/></d:prop></d:propfind>"

        /** PROPFIND 返回里所有 href 的最后一段（已解码）；以 / 结尾的（文件夹自己、子文件夹）不要。 */
        fun parseNames(xml: String): List<String> = HREF.findAll(xml).mapNotNull { m ->
            val raw = m.groupValues[1].trim().replace("&amp;", "&")
            if (raw.isEmpty() || raw.endsWith("/")) return@mapNotNull null
            val last = raw.substringAfterLast('/')
            runCatching { java.net.URLDecoder.decode(last.replace("+", "%2B"), "UTF-8") }.getOrDefault(last).takeIf { it.isNotEmpty() }
        }.distinct().toList()

        /** 地址 → 带结尾 / 的 HttpUrl；不像网址返回 null。 */
        fun normalize(url: String): HttpUrl? {
            val t = url.trim().let { if (it.endsWith("/")) it else "$it/" }
            return t.toHttpUrlOrNull()
        }
    }

    private val base: HttpUrl = normalize(baseUrl) ?: throw CloudError("WebDAV 地址不对")
    private val auth = Credentials.basic(user, password, Charsets.UTF_8)
    private val dir: HttpUrl = base.newBuilder().addPathSegment(folder).addPathSegment("").build()
    private fun fileUrl(name: String): HttpUrl = base.newBuilder().addPathSegment(folder).addPathSegment(name).build()
    private val xml = "application/xml; charset=utf-8".toMediaType()

    private fun exec(b: Request.Builder): Pair<Int, ByteArray> =
        client.newCall(b.header("Authorization", auth).build()).execute().use { r -> r.code to (r.body?.bytes() ?: ByteArray(0)) }

    @Suppress("UNUSED_PARAMETER")
    private fun fail(code: Int, body: ByteArray): Nothing = throw when (code) {
        401 -> CloudError("账号或应用密码不对", needAuth = true)
        403 -> CloudError("没有权限（403）：检查账号是否开通了 WebDAV")
        404 -> CloudError("找不到这个地址（404）")
        429, 503 -> CloudError("服务器限流了，稍后自动重试", retry = true)
        507 -> CloudError("网盘空间不够了")
        in 500..599 -> CloudError("服务器暂时不可用（$code）", retry = true)
        else -> CloudError("WebDAV 请求失败（$code）")
    }

    private fun propfind(url: HttpUrl, depth: String) = exec(
        Request.Builder().url(url).header("Depth", depth).method("PROPFIND", PROPFIND_BODY.toRequestBody(xml))
    )

    /** 建文件夹；已经有了不算错。 */
    fun ensureFolder() {
        val (code, body) = exec(Request.Builder().url(dir).method("MKCOL", null))
        if (code in 200..299 || code == 405 || code == 301) return
        fail(code, body)
    }

    /** 测试连接：账号能登上、文件夹能建。 */
    fun check() {
        val (code, body) = propfind(base, "0")
        if (code !in 200..299) fail(code, body)
        ensureFolder()
    }

    override fun names(): List<String> {
        val (code, body) = propfind(dir, "1")
        if (code == 404) return emptyList()
        if (code !in 200..299) fail(code, body)
        val folderName = folder
        return parseNames(String(body)).filter { it != folderName }
    }

    override fun get(name: String): ByteArray {
        val (code, body) = exec(Request.Builder().url(fileUrl(name)).get())
        if (code !in 200..299) fail(code, body)
        return body
    }

    override fun putFile(name: String, data: ByteArray, mime: String) {
        fun put() = exec(Request.Builder().url(fileUrl(name)).put(data.toRequestBody(mime.toMediaType())))
        var (code, body) = put()
        if (code == 404 || code == 409) { ensureFolder(); put().let { code = it.first; body = it.second } }
        if (code !in 200..299) fail(code, body)
    }

    override fun remove(name: String) {
        val (code, body) = exec(Request.Builder().url(fileUrl(name)).delete())
        if (code in 200..299 || code == 404) return
        fail(code, body)
    }
}
