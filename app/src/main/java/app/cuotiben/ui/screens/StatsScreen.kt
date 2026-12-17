package app.cuotiben.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import app.cuotiben.data.Analysis
import app.cuotiben.data.Dim
import app.cuotiben.data.Question
import app.cuotiben.data.ReviewLog
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import java.util.Calendar

@Composable
fun StatsScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val qs by repo.activeQuestions.collectAsState(initial = null)
    val logs by repo.logs.collectAsState(initial = emptyList())
    var monthBack by rememberSaveable { mutableIntStateOf(0) }
    var dim by rememberSaveable { mutableIntStateOf(0) }
    val list = qs
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(todayCaps(), "统计")
        if (list == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() } } else {
            val now = remember(list, logs) { System.currentTimeMillis() }
            val t = remember(list, logs) { Analysis.today(list, logs, now) }
            val months = remember { (2 downTo 0).map { back -> Calendar.getInstance().apply { add(Calendar.MONTH, -back) } } }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                TextTabs(months.map { "${it.get(Calendar.MONTH) + 1}月" }, 2 - monthBack) { monthBack = 2 - it }
                Spacer(Modifier.height(Space.s10))
                val cal = months[2 - monthBack]
                Box(Modifier.padding(horizontal = Space.sheetMargin)) {
                    MonthSheet(cal, list, logs, t)
                }
                // 两张贴纸咬住纸页下沿
                Row(
                    Modifier.fillMaxWidth().offset(y = -Space.s12).padding(horizontal = Space.margin),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top,
                ) {
                    val total = t.reviewedToday + t.dueNow
                    HalfGauge(if (total == 0) 0f else t.reviewedToday / total.toFloat(), "${t.reviewedToday}", "今日完成", "${t.reviewedToday} / $total 题", tilt = Size.stickerTiltA)
                    BadgePill(Glyph.Flame, "${t.streak} 天", "连续复习", Modifier.padding(top = Space.s26), tilt = Size.stickerTiltB)
                }
                Column(Modifier.padding(horizontal = Space.margin)) {
                    SectionHead("弱点分析", "按弱点分排序")
                }
                TextTabs(Dim.values().map { it.label }, dim) { dim = it }
                val byQ = remember(logs) { logs.groupBy { it.questionId } }
                val groups = remember(list, byQ, dim) { Analysis.groups(list, byQ, Dim.values()[dim]) }
                Column(Modifier.padding(horizontal = Space.margin)) {
                    if (groups.isEmpty()) {
                        Spacer(Modifier.height(Space.s14))
                        NoteCard("还画不出来", when (Dim.values()[dim]) {
                            Dim.Subject -> "记几道错题、复习几次之后，这里会画出最薄弱的学科。"
                            Dim.Cause -> "在录题或题目详情里点一下错因（概念不清、计算失误…），这里就能看出你最常栽在哪。"
                            Dim.Tag -> "给错题加上标签（比如「粗心」「计算」），这里就能按标签找弱点。"
                            Dim.Knowledge -> "给错题标上知识点" + (if (repo.prefs.aiConfigured) "，或在题目里点「自动识别知识点」" else "") + "，这里就能看到最弱的知识点。"
                        }, pencil = false)
                    } else {
                        val top = groups.take(6)
                        val maxS = top.maxOf { it.score }.coerceAtLeast(0.01f)
                        Spacer(Modifier.height(Space.s14))
                        PenBars(top.map { it.score / maxS }, top.map { it.key }, highlight = 0) { i ->
                            nav.push(Route.Review(ReviewMode.Filter(Dim.values()[dim], top[i].key)))
                        }
                        Spacer(Modifier.height(Space.s14))
                        groups.take(10).forEachIndexed { i, g ->
                            WeakRow(i + 1, g) { nav.push(Route.Review(ReviewMode.Filter(Dim.values()[dim], g.key))) }
                            Hairline(Modifier.padding(start = Space.s26 + Space.s10))
                        }
                    }
                    Spacer(Modifier.height(Space.s26))
                }
            }
        }
    }
}

@Composable
private fun WeakRow(rank: Int, w: app.cuotiben.data.Weak, onClick: () -> Unit) {
    val c = LocalHatch.current
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch + Space.s12).press(onClick = onClick).padding(vertical = Space.s10), verticalAlignment = Alignment.CenterVertically) {
        HText("$rank", Type.smallFigure, color = if (rank == 1) c.ink else c.secondary, modifier = Modifier.width(Space.s26))
        Spacer(Modifier.width(Space.s10))
        Column(Modifier.weight(1f)) {
            HText(w.key, Type.rowTitle, maxLines = 1)
            HText("错误率 ${(w.errorRate * 100).toInt()}% · 平均忘 ${"%.1f".format(w.avgLapses)} 次 · 难度 ${"%.1f".format(w.avgDifficulty)}", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary, maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            HText("${(w.score * 100).toInt()}", Type.smallFigure)
            HText("${w.count} 题", Type.capsSmall, color = c.secondary)
        }
        Spacer(Modifier.width(Space.s7))
        GlyphIcon(Glyph.Chevron, tint = c.secondary, size = Size.check * 0.6f)
    }
}

@Composable
private fun MonthSheet(cal: Calendar, qs: List<Question>, logs: List<ReviewLog>, t: Analysis.Today) {
    val c = LocalHatch.current
    val year = cal.get(Calendar.YEAR); val month = cal.get(Calendar.MONTH)
    val first = Calendar.getInstance().apply { clear(); set(year, month, 1) }
    val start = first.timeInMillis
    val days = first.getActualMaximum(Calendar.DAY_OF_MONTH)
    val end = Calendar.getInstance().apply { clear(); set(year, month, 1); add(Calendar.MONTH, 1) }.timeInMillis
    val lead = (first.get(Calendar.DAY_OF_WEEK) + 5) % 7 // 周一开头
    val reviewDays = remember(logs, start) { logs.filter { it.at in start until end }.map { Calendar.getInstance().apply { timeInMillis = it.at }.get(Calendar.DAY_OF_MONTH) }.toSet() }
    val addedByDay = remember(qs, start) { qs.filter { it.createdAt in start until end }.groupBy { Calendar.getInstance().apply { timeInMillis = it.createdAt }.get(Calendar.DAY_OF_MONTH) } }
    val today = Calendar.getInstance()
    val isThisMonth = today.get(Calendar.YEAR) == year && today.get(Calendar.MONTH) == month
    val monthReviews = logs.count { it.at in start until end }
    val monthAdded = qs.count { it.createdAt in start until end }
    val monthRet = logs.filter { it.at in start until end }.let { if (it.isEmpty()) null else it.count { l -> l.rating > 1 } * 100 / it.size }

    HatchSheet {
        Row(Modifier.fillMaxWidth().height(Size.sheetTitleZone), verticalAlignment = Alignment.CenterVertically) {
            Doodle(app.cuotiben.ui.components.Art.Book, Modifier.size(Size.doodle), tilt = Size.doodleTilt)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                HText("${month + 1}月", Type.sheetTitle, align = TextAlign.Center, maxLines = 1)
                HText("$year", Type.rowTitle, align = TextAlign.Center)
            }
            Doodle(app.cuotiben.ui.components.Art.Pencil, Modifier.size(Size.doodle))
        }
        if (isThisMonth) FigureStrip(listOf("${t.dueToday}" to "今日到期", "${t.reviewedToday}" to "今日已复习", (t.retention?.let { "$it%" } ?: "—") to "保持率"))
        else FigureStrip(listOf("$monthAdded" to "新增错题", "$monthReviews" to "复习次数", (monthRet?.let { "$it%" } ?: "—") to "保持率"))
        Spacer(Modifier.height(Space.s12))
        Row(Modifier.fillMaxWidth()) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach { HText(it, Type.caps, color = c.secondary, modifier = Modifier.weight(1f), align = TextAlign.Center) }
        }
        val cells = lead + days
        val rows = (cells + 6) / 7
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth().height(Size.calRow)) {
                for (col in 0 until 7) {
                    val d = r * 7 + col - lead + 1
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (d in 1..days) {
                            val isToday = isThisMonth && d == today.get(Calendar.DAY_OF_MONTH)
                            val future = isThisMonth && d > today.get(Calendar.DAY_OF_MONTH) || (year * 12 + month) > (today.get(Calendar.YEAR) * 12 + today.get(Calendar.MONTH))
                            val added = addedByDay[d]
                            val inner = Modifier.then(if (isToday) Modifier.border(Size.stroke, c.ink, Radius.plate).padding(Space.xs) else Modifier)
                            Box(inner, contentAlignment = Alignment.Center) {
                                if (added != null) {
                                    // 当天记了错题：放一块小图版（用当天第一道的学科色）
                                    Plate(added.last().subject, null, Modifier.size(Size.dayPlateW, Size.dayPlateH), small = true, radius = Size.rDayPlate)
                                } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    val reviewed = d in reviewDays
                                    HText("$d", Type.day, color = when { reviewed -> c.ink; future -> c.faint; else -> c.secondary })
                                    if (reviewed) Box(Modifier.padding(top = Space.xs / 2).size(Space.xs).clip(CircleShape).background(c.ink))
                                    else Spacer(Modifier.height(Space.xs + Space.xs / 2))
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.s20))
    }
}
