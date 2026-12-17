package app.cuotiben.sync

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Google 授权（Identity AuthorizationClient）：drive.appdata 与笔记本 scope 分开申请。 */
object GoogleAuth {
    const val DRIVE = "https://www.googleapis.com/auth/drive.appdata"
    const val NOTEBOOK = "https://www.googleapis.com/auth/notebook"

    fun request(scope: String, email: String?): AuthorizationRequest {
        val b = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(scope)))
        if (!email.isNullOrBlank()) b.setAccount(Account(email, "com.google"))
        return b.build()
    }

    suspend fun authorize(ctx: Context, scope: String, email: String?): AuthorizationResult =
        Identity.getAuthorizationClient(ctx).authorize(request(scope, email)).await()

    /** 后台用：已授权则返回 token；需要用户确认（或未配置 OAuth 客户端）时返回 null。 */
    suspend fun token(ctx: Context, scope: String, email: String?): String? = runCatching {
        val r = authorize(ctx, scope, email)
        if (r.hasResolution()) null else r.accessToken
    }.getOrNull()

    /** 401 后让 Play 服务丢弃缓存 token，下次 authorize 拿新的。 */
    suspend fun invalidate(ctx: Context, token: String) = withContext(Dispatchers.IO) {
        runCatching { GoogleAuthUtil.clearToken(ctx, token) }
    }

    fun emailOf(r: AuthorizationResult): String? = runCatching { r.toGoogleSignInAccount()?.email }.getOrNull()
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
