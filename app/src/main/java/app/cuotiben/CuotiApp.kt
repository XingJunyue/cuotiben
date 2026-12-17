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

class CuotiApp : Application() {
    lateinit var repo: Repo
        private set

    override fun onCreate() {
        super.onCreate()
        repo = Repo(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(Reminder.CHANNEL, "每日复习提醒", NotificationManager.IMPORTANCE_DEFAULT))
        Reminder.schedule(this)
    }
}

object Reminder {
    const val CHANNEL = "due"

    fun schedule(ctx: Context) {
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
        val plan = Analysis.examPlan(repo.prefs, repo.dao.all(), repo.dao.allLogs(), now)
        val text = when {
            plan != null && !plan.passed -> "距考试还有 ${plan.daysLeft} 天，今天目标 ${plan.target} 题"
            due > 0 -> "今天有 $due 道错题到期，花几分钟过一遍吧"
            else -> return Result.success()
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return Result.success()
        val open = PendingIntent.getActivity(
            applicationContext, 0,
            Intent(applicationContext, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, 1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(applicationContext, Reminder.CHANNEL)
            .setSmallIcon(R.drawable.ic_notif).setContentTitle("错题复习").setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(applicationContext).notify(1, n) }
        return Result.success()
    }
}
