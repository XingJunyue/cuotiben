package app.cuotiben.sync

import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Repo 用到的几个调用（测试里可以换成假的）。 */
interface NbApi {
    suspend fun listOwned(): Map<String, String>
    suspend fun findByName(displayName: String): String?
    suspend fun sourceCount(notebook: String): Int?
    suspend fun create(displayName: String): String
    suspend fun addFile(notebook: String, title: String, bytes: ByteArray, mime: String): String
}

/**
 * 笔记本官方 REST（https://notebook.googleapis.com/v1）。
 * 只用到 notebooks.create/list/get 与 sources.list/upload；没有对话/查询接口，问答交给网页。
 * CreateSource 配额 20 次/分钟：调用之间至少间隔 3.2 秒，429 RESOURCE_EXHAUSTED 指数退避。
 */
class NotebookApi(private val token: String, private val project: String) : NbApi {

    private val base = "https://notebook.googleapis.com/v1"
    private val uploadBase = "https://notebook.googleapis.com/upload/v1"
    private val json = "application/json; charset=UTF-8".toMediaType()
    private var lastCreate = 0L

    private fun exec(b: Request.Builder): JSONObject {
        b.header("Authorization", "Bearer $token")
        if (project.isNotBlank()) b.header("x-goog-user-project", project)
        Http.client.newCall(b.build()).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw HttpError(r.code, s.take(600), r.header("Retry-After")?.toLongOrNull())
            return if (s.isBlank()) JSONObject() else JSONObject(s)
        }
    }

    private suspend fun <T> withBackoff(block: () -> T): T {
        var attempt = 0
        while (true) {
            try { return block() } catch (e: HttpError) {
                val retriable = e.code == 429 || e.code in 500..599
                if (!retriable || attempt >= 4) throw e
                val wait = (e.retryAfterSec?.times(1000)) ?: (5_000L shl attempt)
                delay(wait.coerceAtMost(90_000L)); attempt++
            }
        }
    }

    private suspend fun pace() {
        val gap = System.currentTimeMillis() - lastCreate
        if (gap < 3_200) delay(3_200 - gap)
        lastCreate = System.currentTimeMillis()
    }

    /** 自己名下的全部笔记本：displayName → name（notebooks/UUID）。 */
    override suspend fun listOwned(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var page: String? = null
        do {
            val u = "$base/notebooks".toHttpUrl().newBuilder().addQueryParameter("pageSize", "100")
                .addQueryParameter("filter", "notebook.is_owner = true")
                .apply { page?.let { addQueryParameter("pageToken", it) } }.build()
            val o = withBackoff { exec(Request.Builder().url(u).get()) }
            val arr = o.optJSONArray("notebooks")
            for (i in 0 until (arr?.length() ?: 0)) {
                val n = arr!!.getJSONObject(i)
                out[n.optString("displayName")] = n.getString("name")
            }
            page = o.optString("nextPageToken").takeIf { it.isNotEmpty() }
        } while (page != null)
        return out
    }

    override suspend fun findByName(displayName: String): String? = listOwned()[displayName]

    /** 笔记本里现有来源数；接口拿不到时返回 null。 */
    override suspend fun sourceCount(notebook: String): Int? = runCatching {
        val o = withBackoff { exec(Request.Builder().url("$base/$notebook").get()) }
        o.optJSONArray("sources")?.length()?.let { return@runCatching it }
        var n = 0; var page: String? = null
        do {
            val u = "$base/$notebook/sources".toHttpUrl().newBuilder().addQueryParameter("pageSize", "100")
                .apply { page?.let { addQueryParameter("pageToken", it) } }.build()
            val r = withBackoff { exec(Request.Builder().url(u).get()) }
            n += r.optJSONArray("sources")?.length() ?: 0
            page = r.optString("nextPageToken").takeIf { it.isNotEmpty() }
        } while (page != null)
        n
    }.getOrNull()

    override suspend fun create(displayName: String): String =
        withBackoff { exec(Request.Builder().url("$base/notebooks").post(JSONObject().put("display_name", displayName).toString().toRequestBody(json))) }
            .getString("name")

    /** 文字（Markdown）来源。返回 source name。 */
    suspend fun addText(notebook: String, title: String, markdown: String): String {
        pace()
        val body = JSONObject().put("display_name", title).put("mime_type", "text/markdown")
            .put("text_content", JSONObject().put("content", markdown))
        return withBackoff { exec(Request.Builder().url("$base/$notebook/sources").post(body.toString().toRequestBody(json))) }.optString("name")
    }

    /** 文件来源（PDF / 图片，multipart 上传，带显示名）。返回 source name。 */
    override suspend fun addFile(notebook: String, title: String, bytes: ByteArray, mime: String): String {
        pace()
        val meta = JSONObject().put("source", JSONObject().put("display_name", title))
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(json))
            .addPart(bytes.toRequestBody(mime.toMediaType()))
            .build()
        val o = withBackoff { exec(Request.Builder().url("$uploadBase/$notebook/sources:upload?uploadType=multipart").post(body)) }
        return o.optJSONObject("source")?.optString("name") ?: ""
    }
}
