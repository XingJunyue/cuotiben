package app.cuotiben.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import app.cuotiben.data.Analysis
import app.cuotiben.data.Question
import app.cuotiben.data.ReviewLog
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*

@Composable
fun QuestionsScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val qs by repo.questions.collectAsState(initial = null)
    val logs by repo.logs.collectAsState(initial = emptyList())
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val selected = remember { mutableStateListOf<String>() }
    val now = remember(qs, logs) { System.currentTimeMillis() }

    val list = qs
    if (list == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() }; return }
    val order = repo.subjects.map { it.name }
    val subjects = remember(list, order) { list.map { it.subject }.distinct().sortedBy { n -> order.indexOf(n).let { if (it < 0) Int.MAX_VALUE else it } } }
    val tabs = listOf("全部") + subjects
    val f = filter.coerceIn(0, tabs.lastIndex)
    val shown = if (f == 0) list else list.filter { it.subject == tabs[f] }
    val today = remember(list, logs) { Analysis.today(list, logs, now) }
    val plan = remember(list, logs, repo.prefs.examEnabled, repo.prefs.examDate) { Analysis.examPlan(repo.prefs, list, logs, now) }

    Column(Modifier.fillMaxSize()) {
        if (selected.isEmpty()) {
            ScreenHeader(todayCaps(), "错题本") { RoundKey(Glyph.Add, "记一道错题") { nav.push(Route.Edit(null)) } }
        } else {
            ScreenHeader("已选 ${selected.size} 题", "导出选中") {
                RoundKey(Glyph.Export, "导出 PDF") { nav.push(Route.Export(selected.toList())); selected.clear() }
                RoundKey(Glyph.Close, "取消选择") { selected.clear() }
            }
        }
        if (list.isEmpty()) { EmptyNotebook() } else {

            LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Space.margin, end = Space.margin, bottom = Space.s26),
                horizontalArrangement = Arrangement.spacedBy(Space.s16), verticalArrangement = Arrangement.spacedBy(Space.s20),
            ) {
                item(span = { GridItemSpan(3) }) {
                    Column {
                        Spacer(Modifier.height(Space.s10))
                        if (plan != null && !plan.passed) ExamHero(plan) { nav.push(Route.Review(ReviewMode.Exam)) }
                        else if (today.dueNow > 0) DueHero(list.filter { it.due <= now }.minByOrNull { it.due }!!, today) { nav.push(Route.Review(ReviewMode.Due)) }
                        Spacer(Modifier.height(Space.s20))
                        FigureStrip(listOf("${list.size}" to "错题总数", "${today.dueToday}" to "今日到期", "${today.addedThisWeek}" to "本周新增"))
                    }
                }
                item(span = { GridItemSpan(3) }) {
                    TextTabs(tabs, f, Modifier.padding(top = Space.s10), edge = Space.none) { filter = it; selected.clear() }
                }
                item(span = { GridItemSpan(3) }) {
                    SectionHead(if (f == 0) "全部错题" else tabs[f], "${shown.size} 题 · ${shown.count { it.due <= now }} 题到期")
                }
                items(shown, key = { it.id }) { q ->
                    PlateCell(q, logs, selected.contains(q.id), selecting = selected.isNotEmpty(),
                        onLong = { if (!selected.contains(q.id)) selected.add(q.id) },
                    ) {
                        if (selected.isNotEmpty()) { if (selected.contains(q.id)) selected.remove(q.id) else selected.add(q.id) }
                        else nav.push(Route.Detail(q.id))
                    }
                }
            }
        }
    }
}


@Composable
private fun PlateCell(q: Question, logs: List<ReviewLog>, picked: Boolean, selecting: Boolean, onLong: () -> Unit, onClick: () -> Unit) {
    val c = LocalHatch.current
    val thumb = rememberThumb(q)
    val reps = q.reps
    Column(Modifier.press(onLongClick = onLong, onClick = onClick)) {
        Box {
            Plate(q.subject, q.serial, Modifier.fillMaxWidth().aspectRatio(Size.plateAspect), thumb = thumb)
            if (selecting) CheckMarker(if (picked) Mark.Done else Mark.Todo, Modifier.align(Alignment.TopEnd).padding(Space.xs))
            else if (q.due <= System.currentTimeMillis()) Box(Modifier.align(Alignment.TopEnd).padding(Space.s7)) { CheckMarker(Mark.Due, size = Size.statusDot * 2) }
        }
        Spacer(Modifier.height(Space.s10))
        HText(q.title, Type.itemTitle, maxLines = 1)
        Spacer(Modifier.height(Space.xs))
        HText("${shortDate(q.createdAt)} · " + if (reps == 0) "未复习" else "复习 $reps 次", Type.capsSmall, color = c.secondary, maxLines = 1)
    }
}

/** 英雄贴纸：当前最该复习的那道题。 */
@Composable
fun DueHero(q: Question, t: Analysis.Today, onClick: () -> Unit) {
    val c = LocalHatch.current
    val thumb = rememberThumb(q)
    val done = t.reviewedToday; val total = done + t.dueNow
    Box(Modifier.fillMaxWidth().padding(top = Size.ribbonRise)) {
        Sticker(Modifier.fillMaxWidth().height(Size.heroSticker).press(onClick = onClick), pad = Space.s16) {
            Row(Modifier.fillMaxSize()) {
                Plate(q.subject, q.serial, Modifier.size(Size.heroPlateCompactW, Size.heroPlateCompactH).rotate(Size.heroPlateTilt), thumb = thumb)
                Spacer(Modifier.width(Space.s16))
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    LiveLabel("今日到期 · 还有 ${t.dueNow} 题")
                    Spacer(Modifier.height(Space.xs))
                    HText(q.title, Type.screenTitle, maxLines = 1)
                    HText("${q.subject} · ${if (q.lapses > 0) "忘过 ${q.lapses} 次" else "点开就开始复习"}", Type.aside, color = c.secondary, maxLines = 1)
                    Spacer(Modifier.weight(1f))
                    ThinBar(if (total == 0) 0f else done / total.toFloat(), "今日 $done / $total 题")
                }
            }
        }
        Ribbon(Modifier.align(Alignment.TopEnd).offset(x = -Size.ribbonInset, y = -Size.ribbonRise))
    }
}

@Composable
fun ExamHero(p: Analysis.ExamPlan, onClick: () -> Unit) {
    val c = LocalHatch.current; val repo = LocalRepo.current
    val subs = repo.prefs.examSubjects
    Box(Modifier.fillMaxWidth().padding(top = Size.ribbonRise)) {
        Sticker(Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.heroSticker).press(onClick = onClick), pad = Space.s16) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveLabel("考前冲刺", Modifier.weight(1f))
                StatusPill("距考试 ${p.daysLeft} 天", Glyph.Flag)
            }
            Spacer(Modifier.height(Space.s7))
            HText(repo.prefs.examName.ifBlank { "今日目标 ${p.target} 题" }, Type.screenTitle, maxLines = 1)
            HText((if (subs.isEmpty()) "全部学科" else subs.joinToString("、")) + " · 还有 ${p.unseen} 题考前没过", Type.aside, color = c.secondary, maxLines = 1)
            Spacer(Modifier.height(Space.s14))
            ThinBar(if (p.target == 0) 1f else p.done / p.target.toFloat(), "今日 ${p.done} / ${p.target} 题")
        }
        Ribbon(Modifier.align(Alignment.TopEnd).offset(x = -Size.ribbonInset * 5, y = -Size.ribbonRise))
    }
}

@Composable
private fun EmptyNotebook() {
    val nav = LocalNav.current
    Column(Modifier.fillMaxSize().padding(horizontal = Space.margin), verticalArrangement = Arrangement.Center) {
        Doodle(Art.Ruler, Modifier.size(Size.doodle * 2).align(Alignment.CenterHorizontally), tilt = Size.doodleTilt / 4)
        Spacer(Modifier.height(Space.s26))
        NoteCard("第一页", "还没有错题。拍下今天做错的那道，或者把题目抄进来。")
        Spacer(Modifier.height(Space.s26))
        PrimaryButton("记一道错题") { nav.push(Route.Edit(null)) }
    }
}
