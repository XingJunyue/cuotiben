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
    /** 上传一个文件来源，返回 source name（notebooks/…/sources/…）；接口没返回编号时抛错，不当成功。 */
    suspend fun addFile(notebook: String, title: String, bytes: ByteArray, mime: String): String
    /** 读一个来源；不存在（被删了、不是这个账号的）返回 null。网络/服务出错照常抛出。 */
    suspend fun getSource(name: String): NbSource?
}

/** 笔记本接口的回应不对（不是网络问题）：显示 [message] 给用户。 */
class NbError(message: String) : Exception(message)

/** 来源的处理状态：PROCESSING（笔记本还在读）、ACTIVE（可以问了）、FAILED（读不了，见 [error]）。 */
data class NbSource(val name: String, val displayName: String, val state: String, val error: String = "") {
    val notebook: String get() = notebookOf(name)
    val ready: Boolean get() = state == ACTIVE || state.isEmpty() || state == "STATE_UNSPECIFIED"
    val failed: Boolean get() = state == FAILED || state == "DELETING"
    companion object {
        const val PROCESSING = "PROCESSING"; const val ACTIVE = "ACTIVE"; const val FAILED = "FAILED"
        /** notebooks/A/sources/B → notebooks/A；不是这种格式返回空串。 */
        fun notebookOf(source: String): String =
            Regex("^(notebooks/[^/]+)/sources/[^/]+$").find(source)?.groupValues?.get(1) ?: ""
        fun isSourceName(s: String?): Boolean = s != null && notebookOf(s).isNotEmpty()

        /** 解析 Source JSON（文档字段为 state；兼容 status / sourceState 等写法）。 */
        fun parse(o: JSONObject): NbSource {
            val st = listOf("state", "status", "sourceState", "processingState").firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotEmpty() } }
                ?: o.optJSONObject("settings")?.optString("status")?.takeIf { it.isNotEmpty() } ?: ""
            val norm = when (st.uppercase()) {
                "ACTIVE", "READY", "SOURCE_STATUS_ENABLED", "COMPLETE", "COMPLETED", "DONE" -> ACTIVE
                "PROCESSING", "PREPARING", "PENDING", "SOURCE_STATUS_PENDING", "IN_PROGRESS", "INGESTING" -> PROCESSING
                "FAILED", "ERROR", "SOURCE_STATUS_ERROR" -> FAILED
                else -> st.uppercase()
            }
            val err = o.optJSONObject("error")?.let { it.optString("message").ifEmpty { it.toString() } } ?: ""
            return NbSource(o.optString("name"), o.optString("displayName", o.optString("display_name")), norm, err)
        }
    }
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
        // 文档：响应为 {"source": {...}}；兼容直接返回 Source 的写法
        val name = (o.optJSONObject("source")?.optString("name") ?: "").ifEmpty { o.optString("name") }
        if (!NbSource.isSourceName(name)) throw NbError("上传后笔记本没返回来源编号，这道题没算上传成功")
        return name
    }

    override suspend fun getSource(name: String): NbSource? = try {
        NbSource.parse(withBackoff { exec(Request.Builder().url("$base/$name").get()) })
    } catch (e: HttpError) {
        if (e.code == 404) null else throw e
    }
}
