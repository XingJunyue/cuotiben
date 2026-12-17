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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import app.cuotiben.data.Analysis
import app.cuotiben.data.ErrorCause
import app.cuotiben.data.QFilter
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
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var qf by remember { mutableStateOf(QFilter()) }
    var sheet by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    val now = remember(qs, logs) { System.currentTimeMillis() }

    val list = qs
    if (list == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() } } else {
    val active = remember(list) { list.filter { !it.archived } }
    val order = repo.subjects.map { it.name }
    val subjects = remember(list, order) { list.map { it.subject }.distinct().sortedBy { n -> order.indexOf(n).let { if (it < 0) Int.MAX_VALUE else it } } }
    val tabs = listOf("全部") + subjects
    val f = filter.coerceIn(0, tabs.lastIndex)
    val eff = qf.copy(subject = if (f == 0) null else tabs[f])
    val shown = remember(list, eff, now) { eff.apply(list, now) }
    val today = remember(active, logs) { Analysis.today(active, logs, now) }
    val plan = remember(active, logs, repo.prefs.examsJson) { Analysis.examPlan(repo.exams, active, logs, now) }
    val filtering = eff.query.isNotBlank() || eff.sheetCount > 0

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        if (selected.isEmpty()) {
            ScreenHeader(todayCaps(), "错题本") {
                RoundKey(Glyph.Search, "搜索") { searchOpen = !searchOpen; if (!searchOpen) qf = qf.copy(query = "") }
                RoundKey(Glyph.Add, "记一道错题") { nav.push(Route.Edit(null)) }
            }
        } else {
            ScreenHeader("已选 ${selected.size} 题", "导出选中") {
                RoundKey(Glyph.Export, "导出 PDF") { nav.push(Route.Export(selected.toList())); selected.clear() }
                RoundKey(Glyph.Close, "取消选择") { selected.clear() }
            }
        }
        if (searchOpen) SearchBar(qf.query, { qf = qf.copy(query = it) }) { searchOpen = false; qf = qf.copy(query = "") }
        if (list.isEmpty()) { EmptyNotebook() } else {

            LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = Space.margin, end = Space.margin, bottom = Space.s26),
                horizontalArrangement = Arrangement.spacedBy(Space.s16), verticalArrangement = Arrangement.spacedBy(Space.s20),
            ) {
                if (!filtering) item(span = { GridItemSpan(3) }) {
                    Column {
                        Spacer(Modifier.height(Space.s10))
                        if (plan != null) ExamHero(plan) { nav.push(Route.Review(ReviewMode.Exam)) }
                        else if (today.dueNow > 0) DueHero(active.filter { it.due <= now }.minByOrNull { it.due }!!, today) { nav.push(Route.Review(ReviewMode.Due)) }
                        Spacer(Modifier.height(Space.s20))
                        FigureStrip(listOf("${active.size}" to "在学错题", "${today.dueToday}" to "今日到期", "${today.addedThisWeek}" to "本周新增"))
                    }
                }
                item(span = { GridItemSpan(3) }) {
                    TextTabs(tabs, f, Modifier.padding(top = Space.s10), edge = Space.none, trailing = {
                        Box {
                            RoundKey(Glyph.Filter, "筛选") { sheet = true }
                            if (eff.sheetCount > 0) Box(Modifier.align(Alignment.TopEnd).padding(Space.s7)) { CheckMarker(Mark.Due, size = Size.statusDot * 2) }
                        }
                    }) { filter = it; selected.clear() }
                }
                item(span = { GridItemSpan(3) }) {
                    val head = when { eff.status == 1 -> "已归档"; f == 0 -> if (filtering) "筛选结果" else "全部错题"; else -> tabs[f] }
                    Column {
                        SectionHead(head, "${shown.size} 题" + if (eff.status == 0) " · ${shown.count { it.due <= now }} 题到期" else "")
                        if (filtering) TextLink("清除筛选", Modifier.align(Alignment.Start)) { qf = QFilter() }
                        if (shown.isEmpty()) NoteCard("没找到", if (eff.status == 0 && list.any { it.archived }) "换个词或放宽筛选；已归档的题在「筛选 › 掌握状态」里。" else "换个词或放宽筛选试试。", pencil = false)
                    }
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
    FilterSheet(sheet, { sheet = false }, list, tabs, f, { filter = it }, qf, { qf = it }, shown.size)
    }
    }
}

@Composable
private fun SearchBar(value: String, onValue: (String) -> Unit, onClose: () -> Unit) {
    val c = LocalHatch.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = Space.margin - Space.xs), verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(Glyph.Search, tint = c.secondary)
        Spacer(Modifier.width(Space.s10))
        Box(Modifier.weight(1f).padding(vertical = Space.s10)) {
            if (value.isEmpty()) HText("搜题目、答案、笔记、标签", Type.aside, color = c.faint, maxLines = 1)
            BasicTextField(value, onValue, singleLine = true, textStyle = Type.rowTitle.copy(color = c.ink), cursorBrush = SolidColor(c.ink),
                modifier = Modifier.fillMaxWidth().focusRequester(focus))
        }
        RoundKey(Glyph.Close, "关闭搜索", onClick = onClose)
    }
    Hairline(Modifier.padding(horizontal = Space.margin))
}

/** 筛选 sheet：科目、标签、错因、日期、掌握状态。改动即时生效。 */
@Composable
private fun FilterSheet(
    visible: Boolean, onDismiss: () -> Unit, all: List<Question>, tabs: List<String>, tab: Int, onTab: (Int) -> Unit,
    qf: QFilter, onChange: (QFilter) -> Unit, count: Int,
) {
    val c = LocalHatch.current
    val tags = remember(all) { all.flatMap { it.tagList }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(30) }
    val dates = listOf(0 to "全部", 7 to "近 7 天", 30 to "近 30 天", -30 to "30 天以前")
    val status = listOf("学习中", "已归档", "全部")
    BottomSheet(visible, onDismiss, "筛选") {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
            HText("科目", Type.caps, color = c.secondary)
            ChipRow(tabs, setOf(tabs[tab])) { onTab(tabs.indexOf(it)) }
            HText("错因", Type.caps, color = c.secondary)
            ChipRow(ErrorCause.all, qf.causes) { x -> onChange(qf.copy(causes = if (x in qf.causes) qf.causes - x else qf.causes + x)) }
            if (tags.isNotEmpty()) {
                HText("标签", Type.caps, color = c.secondary)
                ChipRow(tags, qf.tags) { x -> onChange(qf.copy(tags = if (x in qf.tags) qf.tags - x else qf.tags + x)) }
            }
            HText("记录日期", Type.caps, color = c.secondary)
            ChipRow(dates.map { it.second }, setOf(dates.first { it.first == qf.days }.second)) { l -> onChange(qf.copy(days = dates.first { it.second == l }.first)) }
            HText("掌握状态", Type.caps, color = c.secondary)
            ChipRow(status, setOf(status[qf.status.coerceIn(0, 2)])) { l -> onChange(qf.copy(status = status.indexOf(l))) }
            Spacer(Modifier.height(Space.s14))
        }
        Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s12)) {
            PrimaryButton("看 $count 题") { onDismiss() }
            if (qf.sheetCount > 0 || tab != 0) TextLink("清除筛选", Modifier.align(Alignment.CenterHorizontally)) { onChange(QFilter(query = qf.query)); onTab(0) }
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
            else if (q.due <= System.currentTimeMillis() && !q.archived) Box(Modifier.align(Alignment.TopEnd).padding(Space.s7)) { CheckMarker(Mark.Due, size = Size.statusDot * 2) }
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
    val c = LocalHatch.current
    val subs = p.exam.subjects
    Box(Modifier.fillMaxWidth().padding(top = Size.ribbonRise)) {
        Sticker(Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.heroSticker).press(onClick = onClick), pad = Space.s16) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveLabel(if (p.upcoming > 1) "考前冲刺 · ${p.upcoming} 场" else "考前冲刺", Modifier.weight(1f))
                StatusPill(if (p.daysLeft == 0) "今天考试" else "还有 ${p.daysLeft} 天", Glyph.Flag)
            }
            Spacer(Modifier.height(Space.s7))
            HText(p.exam.name.ifBlank { "今日目标 ${p.target} 题" }, Type.screenTitle, maxLines = 1)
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
