package app.cuotiben

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import app.cuotiben.data.Analysis
import app.cuotiben.data.Repo
import app.cuotiben.fsrs.Fsrs
import java.util.Calendar
import java.util.concurrent.TimeUnit

class CuotiApp : Application(), Configuration.Provider {
    /** WorkManager 按需初始化：即使启动器没跑（或被系统/ROM 拦了），getInstance 也不会抛异常。 */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setMinimumLoggingLevel(android.util.Log.INFO).build()

    private var _repo: Repo? = null
    /** 首次访问时若启动阶段没建成，会再试一次；仍失败就抛出（由 CrashGuard 记录）。 */
    val repo: Repo
        get() = _repo ?: Repo(this).also { _repo = it }
    val repoReady get() = _repo != null

    /** 启动阶段失败的步骤（不致命，已跳过；只写日志，不弹崩溃页）。 */
    val initErrors = mutableListOf<Pair<String, Throwable>>()

    private fun step(name: String, block: () -> Unit) {
        runCatching(block).onFailure { e ->
            initErrors += name to e
            android.util.Log.e("CuotiApp", "init step failed: $name", e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { CrashGuard.install(this) }
        step("Repo") { _repo = Repo(this) }
        step("通知渠道") {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(Reminder.CHANNEL, "每日复习提醒", NotificationManager.IMPORTANCE_DEFAULT))
        }
        step("每日提醒") { if (_repo != null) Reminder.scheduleOrThrow(this) }
        step("笔记本每日上传") { Repo.scheduleNotebook(this) }
        // 每小时自动同步只在当前同步位置配好后排（对当前后端生效）
        step("每小时自动同步") { if (_repo?.prefs?.syncReady == true) Repo.scheduleHourlySync(this) }
    }
}

object Reminder {
    const val CHANNEL = "due"

    fun schedule(ctx: Context) {
        runCatching { scheduleOrThrow(ctx) }.onFailure { android.util.Log.w("Reminder", "schedule failed", it) }
    }

    fun scheduleOrThrow(ctx: Context) {
        val repo = (ctx.applicationContext as CuotiApp).repo
        val wm = WorkManager.getInstance(ctx)
        if (!repo.prefs.reminderEnabled) { wm.cancelUniqueWork("reminder"); return }
        val now = Calendar.getInstance()
        val at = Calendar.getInstance().apply {
            val m = repo.prefs.reminderMinuteOfDay.toInt()
            set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (before(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
        val req = PeriodicWorkRequestBuilder<ReminderWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(at.timeInMillis - now.timeInMillis, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniquePeriodicWork("reminder", ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}

class ReminderWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val repo = (applicationContext as CuotiApp).repo
        if (!repo.prefs.reminderEnabled) return Result.success()
        val now = System.currentTimeMillis()
        val due = repo.dao.dueCount(Analysis.startOfDay(now) + Fsrs.DAY)
        val plan = Analysis.examPlan(repo.exams, repo.dao.all().filter { !it.archived }, repo.dao.allLogs(), now)
        val text = when {
            plan != null && plan.target > 0 -> "${plan.exam.name.ifBlank { "考试" }}" + (if (plan.daysLeft == 0) "就在今天" else "还有 ${plan.daysLeft} 天") + "，今天目标 ${plan.target} 题"
            due > 0 -> "今天有 $due 道错题到期，花几分钟过一遍吧"
            else -> return Result.success()
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return Result.success()
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, app.cuotiben.ui.Tabs.REVIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(applicationContext, Reminder.CHANNEL)
            .setSmallIcon(R.drawable.ic_notif).setContentTitle("错题复习").setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(applicationContext).notify(1, n) }
        return Result.success()
    }
}
