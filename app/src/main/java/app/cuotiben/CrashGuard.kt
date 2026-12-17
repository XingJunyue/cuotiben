package app.cuotiben

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃安全网：未捕获异常写入 filesDir/last_crash.txt，再交给系统原来的处理器；
 * 下次启动时 MainActivity 先显示「上次崩溃了」页面（可复制），然后继续进入应用。
 */
object CrashGuard {
    private const val FILE = "last_crash.txt"
    @Volatile private var installed = false

    fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext ?: ctx
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { record(app, "线程 ${t.name} 未捕获异常", e) }
            if (prev != null) prev.uncaughtException(t, e)
            else { android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10) }
        }
    }

    fun stackOf(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    fun header(ctx: Context): String {
        val v = runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            "${pi.versionName} (${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()})"
        }.getOrDefault("?")
        return "错题本 $v · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n" +
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()) + "\n"
    }

    /** 追加一条记录（启动时的非致命错误也写进来，方便排查）。 */
    fun record(ctx: Context, what: String, e: Throwable) {
        val f = file(ctx)
        val text = (if (f.exists()) f.readText() + "\n\n" else header(ctx)) + "== $what ==\n" + stackOf(e)
        f.writeText(text.takeLast(200_000))
    }

    fun pending(ctx: Context): String? = runCatching { file(ctx).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() } }.getOrNull()

    fun clear(ctx: Context) { runCatching { file(ctx).delete() } }
}
