package app.cuotiben.sync

import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 百度网盘开放平台（xpan）。按官方文档实现，**还没有对真实服务测试过**（等 AppKey）。
 *
 * - 授权：简化模式（Implicit Grant，官方推荐给「无 server 端」的移动应用）：
 *   `openapi.baidu.com/oauth/2.0/authorize?response_type=token&client_id=AppKey&redirect_uri=oob&scope=basic,netdisk`，
 *   用户在应用内网页里登录同意后跳到 `…/oauth/2.0/login_success#expires_in=…&access_token=…`，从 # 后面取令牌。
 *   不需要 SecretKey（不放进 APK），令牌 30 天有效、不能刷新，过期后重新授权一次。
 * - 文件只放在 `/apps/{应用名}/` 下（xpan 上传接口只允许这个目录），一层平铺。
 * - 上传：precreate → superfile2（4 MB 一片）→ create；下载：filemetas 拿 dlink 再带令牌 GET（UA 用 pan.baidu.com）。
 */
class BaiduPanFolder(
    private val token: String,
    appDir: String,
    private val client: OkHttpClient = Http.client,
) : FolderStore {
    companion object {
        private const val PAN = "https://pan.baidu.com/rest/2.0/xpan"
        private const val PCS = "https://d.pcs.baidu.com/rest/2.0/pcs/superfile2"
        private const val UA = "pan.baidu.com"
        const val BLOCK = 4 * 1024 * 1024

        fun authorizeUrl(appKey: String): String =
            "https://openapi.baidu.com/oauth/2.0/authorize?response_type=token&client_id=$appKey&redirect_uri=oob&scope=basic,netdisk&display=mobile"

        /** 授权成功页的地址里取出 (令牌, 有效秒数)；不是成功页返回 null。 */
        fun parseCallback(url: String): Pair<String, Long>? {
            if (!url.contains("login_success")) return null
            val frag = url.substringAfter('#', "")
            val kv = frag.split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") } }.toMap()
            val t = kv["access_token"]?.takeIf { it.isNotBlank() } ?: return null
            return t to (kv["expires_in"]?.toLongOrNull() ?: 2592000L)
        }

        fun md5(b: ByteArray, from: Int = 0, to: Int = b.size): String =
            MessageDigest.getInstance("MD5").apply { update(b, from, to - from) }.digest().joinToString("") { "%02x".format(it) }

        /** 每 4 MB 一片的 MD5（小于 4 MB 就是整份文件的 MD5）。 */
        fun blockList(b: ByteArray): List<String> =
            if (b.isEmpty()) listOf(md5(b)) else (b.indices step BLOCK).map { md5(b, it, minOf(it + BLOCK, b.size)) }

        /** errno → 中文原因。 */
        fun errnoText(e: Int): CloudError = when (e) {
            -6, 111, 110 -> CloudError("百度网盘授权过期了，请重新授权", needAuth = true)
            -7 -> CloudError("文件名不对或没有权限")
            -8 -> CloudError("文件已经存在")
            -9, 12, 31066 -> CloudError("网盘里找不到这个文件")
            -10 -> CloudError("网盘空间不够了")
            31034, 9013 -> CloudError("请求太频繁，稍后自动重试", retry = true)
            else -> CloudError("百度网盘出错（$e）")
        }
    }

    /** 例如 /apps/错题本 */
    private val root = "/apps/" + appDir.trim('/')
    private fun path(name: String) = "$root/$name"
    /** 文件名 → fs_id（下载要用）；[names] 时刷新。 */
    private val fsIds = HashMap<String, Long>()

    private fun call(req: Request.Builder): JSONObject {
        client.newCall(req.header("User-Agent", UA).build()).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (r.code == 401) throw CloudError("百度网盘授权过期了，请重新授权", needAuth = true)
            if (r.code == 429 || r.code >= 500) throw CloudError("百度网盘暂时不可用（${r.code}）", retry = true)
            val o = runCatching { JSONObject(s) }.getOrElse { throw CloudError("百度网盘返回了看不懂的内容（${r.code}）") }
            val e = if (o.has("errno")) o.optInt("errno") else o.optInt("error_code", 0)
            if (e != 0) throw errnoText(e)
            return o
        }
    }

    private fun url(api: String, method: String, extra: Map<String, String> = emptyMap()) =
        "$PAN/$api".toHttpUrl().newBuilder().addQueryParameter("method", method).addQueryParameter("access_token", token)
            .apply { extra.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    /** 测试授权：读一下用户信息。 */
    fun check() { call(Request.Builder().url(url("nas", "uinfo"))) }

    override fun names(): List<String> {
        fsIds.clear()
        val out = mutableListOf<String>()
        var start = 0
        while (true) {
            val o = try {
                call(Request.Builder().url(url("file", "list", mapOf("dir" to root, "start" to "$start", "limit" to "1000", "web" to "0"))))
            } catch (e: CloudError) {
                if (e.friendly.contains("找不到")) return emptyList() else throw e
            }
            val arr = o.optJSONArray("list") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                if (f.optInt("isdir") == 1) continue
                val n = f.optString("server_filename").ifEmpty { f.optString("path").substringAfterLast('/') }
                fsIds[n] = f.optLong("fs_id"); out += n
            }
            if (arr.length() < 1000) break
            start += 1000
        }
        return out
    }

    override fun get(name: String): ByteArray {
        val id = fsIds[name] ?: run { names(); fsIds[name] } ?: throw CloudError("网盘里找不到这个文件")
        val meta = call(Request.Builder().url("$PAN/multimedia".toHttpUrl().newBuilder()
            .addQueryParameter("method", "filemetas").addQueryParameter("access_token", token)
            .addQueryParameter("fsids", JSONArray().put(id).toString()).addQueryParameter("dlink", "1").build()))
        val dlink = meta.optJSONArray("list")?.optJSONObject(0)?.optString("dlink").orEmpty()
        if (dlink.isEmpty()) throw CloudError("网盘没给下载地址")
        val u = dlink.toHttpUrl().newBuilder().addQueryParameter("access_token", token).build()
        client.newCall(Request.Builder().url(u).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw if (r.code >= 500) CloudError("百度网盘暂时不可用（${r.code}）", retry = true) else CloudError("下载失败（${r.code}）")
            return r.body?.bytes() ?: ByteArray(0)
        }
    }

    override fun putFile(name: String, data: ByteArray, mime: String) {
        val p = path(name)
        val blocks = JSONArray(blockList(data)).toString()
        val pre = call(Request.Builder().url(url("file", "precreate")).post(FormBody.Builder()
            .add("path", p).add("size", "${data.size}").add("isdir", "0").add("autoinit", "1").add("rtype", "3")
            .add("block_list", blocks).build()))
        val uploadId = pre.optString("uploadid")
        if (uploadId.isEmpty()) throw CloudError("百度网盘没给上传编号")
        val need = pre.optJSONArray("block_list")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty().ifEmpty { listOf(0) }
        for (seq in need) {
            val from = seq * BLOCK; val to = minOf(from + BLOCK, data.size)
            if (from > data.size) continue
            val part = data.copyOfRange(from, to)
            val u = PCS.toHttpUrl().newBuilder().addQueryParameter("method", "upload").addQueryParameter("access_token", token)
                .addQueryParameter("type", "tmpfile").addQueryParameter("path", p).addQueryParameter("uploadid", uploadId)
                .addQueryParameter("partseq", "$seq").build()
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", name, part.toRequestBody("application/octet-stream".toMediaType())).build()
            call(Request.Builder().url(u).post(body))
        }
        val made = call(Request.Builder().url(url("file", "create")).post(FormBody.Builder()
            .add("path", p).add("size", "${data.size}").add("isdir", "0").add("rtype", "3")
            .add("uploadid", uploadId).add("block_list", blocks).build()))
        if (made.has("fs_id")) fsIds[name] = made.optLong("fs_id")
    }

    override fun remove(name: String) {
        try {
            call(Request.Builder().url(url("file", "filemanager", mapOf("opera" to "delete"))).post(FormBody.Builder()
                .add("async", "0").add("filelist", JSONArray().put(path(name)).toString()).build()))
        } catch (e: CloudError) { if (!e.friendly.contains("找不到")) throw e }
        fsIds.remove(name)
    }
}
