package app.cuotiben.sync

import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
}

class HttpError(val code: Int, val body: String, val retryAfterSec: Long? = null) : IOException("HTTP $code") {
    /** 给用户看的简短中文（不含任何密钥/令牌）。 */
    fun friendly(): String = when (code) {
        401 -> "授权已失效，请重新登录"
        403 -> if (body.contains("SERVICE_DISABLED") || body.contains("has not been used")) "云端接口未在 GCP 项目中启用" else "没有权限（403）"
        404 -> "找不到资源（404）"
        429 -> "请求太频繁，稍后自动重试"
        in 500..599 -> "服务器暂时不可用（$code）"
        else -> "请求失败（$code）"
    }
}
