package app.cuotiben.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

data class DriveFile(val id: String, val name: String, val updatedAt: Long)

/** 同步用到的 Drive 调用（测试里换成假的）。 */
interface DriveApi {
    fun list(): List<DriveFile>
    fun download(id: String): ByteArray
    /** 新建或覆盖。返回 fileId。 */
    fun put(existingId: String?, name: String, mime: String, data: ByteArray, updatedAt: Long): String
    fun delete(id: String)
}

/** Google Drive v3 REST，只在 appDataFolder（应用私有、对用户隐藏的空间）里读写。 */
class Drive(private val token: String) : DriveApi {
    private val api = "https://www.googleapis.com/drive/v3"
    private val upload = "https://www.googleapis.com/upload/drive/v3"
    private val json = "application/json; charset=UTF-8".toMediaType()

    private fun call(req: Request.Builder): ByteArray {
        Http.client.newCall(req.header("Authorization", "Bearer $token").build()).execute().use { r ->
            val b = r.body?.bytes() ?: ByteArray(0)
            if (!r.isSuccessful) throw HttpError(r.code, String(b).take(600), r.header("Retry-After")?.toLongOrNull())
            return b
        }
    }

    override fun list(): List<DriveFile> {
        val out = mutableListOf<DriveFile>()
        var page: String? = null
        do {
            val u = "$api/files".toHttpUrl().newBuilder()
                .addQueryParameter("spaces", "appDataFolder")
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("fields", "nextPageToken,files(id,name,appProperties)")
                .apply { page?.let { addQueryParameter("pageToken", it) } }.build()
            val o = JSONObject(String(call(Request.Builder().url(u))))
            val arr = o.optJSONArray("files")
            for (i in 0 until (arr?.length() ?: 0)) {
                val f = arr!!.getJSONObject(i)
                val up = f.optJSONObject("appProperties")?.optString("updatedAt")?.toLongOrNull() ?: 0L
                out += DriveFile(f.getString("id"), f.getString("name"), up)
            }
            page = o.optString("nextPageToken").takeIf { it.isNotEmpty() }
        } while (page != null)
        return out
    }

    override fun download(id: String): ByteArray = call(Request.Builder().url("$api/files/$id?alt=media"))

    /** 新建或覆盖。返回 fileId。 */
    override fun put(existingId: String?, name: String, mime: String, data: ByteArray, updatedAt: Long): String {
        val meta = JSONObject().put("name", name).put("appProperties", JSONObject().put("updatedAt", updatedAt.toString()))
        if (existingId == null) meta.put("parents", org.json.JSONArray().put("appDataFolder"))
        val body = MultipartBody.Builder().setType("multipart/related".toMediaType())
            .addPart(meta.toString().toRequestBody(json))
            .addPart(data.toRequestBody(mime.toMediaType()))
            .build()
        val req = if (existingId == null) Request.Builder().url("$upload/files?uploadType=multipart&fields=id").post(body)
        else Request.Builder().url("$upload/files/$existingId?uploadType=multipart&fields=id").patch(body)
        return JSONObject(String(call(req))).getString("id")
    }

    override fun delete(id: String) {
        try { call(Request.Builder().url("$api/files/$id").delete()) } catch (e: HttpError) { if (e.code != 404) throw e }
    }
}
