package app.cuotiben.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalContext
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import app.cuotiben.CuotiApp
import app.cuotiben.MainActivity
import app.cuotiben.data.Analysis
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.ui.theme.DarkHatch
import app.cuotiben.ui.theme.LightHatch

/** 小组件显示的内容。[examDays] = 最近一场考试还有几天（当天 = 0），没有考试为 null。 */
/** [examLeft] = 这场考试（只算它的科目）今天还要过几题；该科没题时为 null。 */
data class WidgetData(val due: Int, val examName: String?, val examDays: Int?, val examLeft: Int? = null)

/** 桌面小组件：今天到期题数 + 最近一场考试倒计时；点一下打开「复习」。 */
class CuotiWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = runCatching { load(context) }.getOrDefault(WidgetData(0, null, null))
        provideContent { WidgetContent(data) }
    }

    companion object {
        suspend fun load(ctx: Context): WidgetData {
            val repo = (ctx.applicationContext as CuotiApp).repo
            val now = System.currentTimeMillis()
            val due = repo.dao.dueCount(Analysis.startOfDay(now) + Fsrs.DAY)
            val e = Analysis.upcomingExams(repo.exams, now).firstOrNull()
                ?: return WidgetData(due, null, null)
            val p = Analysis.planFor(e, repo.dao.all().filter { !it.archived }, repo.dao.allLogs(), now)
            return WidgetData(due, e.name.ifBlank { "考试" }, p.daysLeft, if (p.pool == 0) null else p.queue.size)
        }

        /** 有小组件时重画；没有就什么也不做。 */
        suspend fun refresh(ctx: Context) { CuotiWidget().updateAll(ctx) }
    }
}

class CuotiWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CuotiWidget()
}

private val paper = ColorProvider(LightHatch.sticker, DarkHatch.sticker)
private val ink = ColorProvider(LightHatch.ink, DarkHatch.ink)
private val secondary = ColorProvider(LightHatch.secondary, DarkHatch.secondary)
private val green = ColorProvider(LightHatch.green, LightHatch.green)

fun widgetExamLine(d: WidgetData): String? = d.examName?.let { n ->
    (if (d.examDays == 0) "$n · 今天考试" else "$n · 还有 ${d.examDays} 天") + (d.examLeft?.takeIf { it > 0 }?.let { " · 今日 $it 题" } ?: "")
}

@Composable
fun WidgetContent(d: WidgetData) {
    val ctx = LocalContext.current
    val open = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, app.cuotiben.ui.Tabs.REVIEW)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    Column(
        GlanceModifier.fillMaxSize().cornerRadius(18.dp).background(paper).padding(horizontal = 14.dp, vertical = 10.dp).clickable(actionStartActivity(open)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("今日到期", style = TextStyle(color = secondary, fontSize = 11.sp, fontWeight = FontWeight.Medium))
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${d.due}", style = TextStyle(color = ink, fontSize = 28.sp, fontWeight = FontWeight.Bold))
            Text(" 题", style = TextStyle(color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold))
        }
        Spacer(GlanceModifier.height(2.dp))
        val exam = widgetExamLine(d)
        Text(exam ?: if (d.due == 0) "今天的复习完成了" else "点一下开始复习", maxLines = 1,
            style = TextStyle(color = if (exam != null) green else secondary, fontSize = 12.sp, fontWeight = if (exam != null) FontWeight.Medium else FontWeight.Normal))
    }
}
