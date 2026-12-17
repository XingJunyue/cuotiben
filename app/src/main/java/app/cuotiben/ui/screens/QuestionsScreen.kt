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
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.cuotiben.data.Analysis
import app.cuotiben.data.ErrorCause
import app.cuotiben.data.QFilter
import app.cuotiben.data.Question
import app.cuotiben.data.ReviewLog
import app.cuotiben.data.Shelf
import app.cuotiben.data.Subjects
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*

@Composable
fun QuestionsScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current
    val qs by repo.questions.collectAsState(initial = null)
    val logs by repo.logs.collectAsState(initial = emptyList())
    val selected = remember { mutableStateListOf<String>() }
    val now = remember(qs, logs) { System.currentTimeMillis() }
    val list = qs
    if (list == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() }; return }
    val subjects = repo.subjects
    val books = remember(list, subjects, now) { Shelf.books(list, subjects, now) }
    // 打开的本子被删掉/改名了：回书架
    val open = nav.book?.takeIf { k -> books.any { it.key == k } }
    LaunchedEffect(open, nav.book) { if (nav.book != null && open == null) nav.book = null }
    LaunchedEffect(open) { selected.clear() }
    // 返回键：从本子回书架（上面盖着别的页面时不抢）
    androidx.activity.compose.BackHandler(enabled = open != null && nav.stack.isEmpty() && selected.isEmpty()) { nav.book = null }
    androidx.activity.compose.BackHandler(enabled = selected.isNotEmpty() && nav.stack.isEmpty()) { selected.clear() }
    if (open == null) ShelfView(list, logs, books, now, selected)
    else NotebookView(books.first { it.key == open }, list, logs, now, selected)
}

/** 列表滚动位置：离开（进题目、换栏、回书架）时记下，下次回来接着看。 */
@Composable
private fun rememberGridMemory(key: String): LazyGridState {
    val nav = LocalNav.current
    val st = remember(key) { nav.scroll[key].let { LazyGridState(it?.first ?: 0, it?.second ?: 0) } }
    DisposableEffect(key) { onDispose { nav.scroll[key] = st.firstVisibleItemIndex to st.firstVisibleItemScrollOffset } }
    return st
}

@Composable
private fun SelectionHeader(selected: MutableList<String>) {
    val nav = LocalNav.current
    ScreenHeader("已选 ${selected.size} 题 · 长按可多选", "导出选中") {
        RoundKey(Glyph.Export, "导出 PDF") { nav.push(Route.Export(selected.toList())); selected.clear() }
        RoundKey(Glyph.Close, "取消选择") { selected.clear() }
    }
}

/** 书架：每门科目一本错题本；顶上的搜索框搜全部科目。 */
@Composable
private fun ShelfView(list: List<Question>, logs: List<ReviewLog>, books: List<Shelf.Book>, now: Long, selected: MutableList<String>) {
    val repo = LocalRepo.current; val nav = LocalNav.current
    var qf by remember { mutableStateOf(QFilter()) }
    var sheet by remember { mutableStateOf(false) }
    val active = remember(list) { list.filter { !it.archived } }
    val filtering = qf.query.isNotBlank() || qf.sheetCount > 0
    val shown = remember(list, qf, now) { qf.apply(list, now) }
    val today = remember(active, logs) { Analysis.today(active, logs, now) }
    val plan = remember(active, logs, repo.prefs.examsJson) { Analysis.examPlan(repo.exams, active, logs, now) }
    val grid = rememberGridMemory("shelf")
    LaunchedEffect(filtering) { if (!filtering) selected.clear() }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        if (selected.isEmpty()) ScreenHeader(todayCaps(), "错题本") { RoundKey(Glyph.Edit, "手动录入") { nav.push(Route.Edit(null)) } }
        else SelectionHeader(selected)
        if (list.isEmpty()) { EmptyNotebook(null) } else {
            SearchBar(qf.query, "搜全部科目的题目、答案、笔记", { qf = qf.copy(query = it) }, filterCount = qf.sheetCount) { sheet = true }
            // 6 列：本子和搜索结果的图版都占 2 列（一行三本 / 三块），一屏能看到整排书架
            LazyVerticalGrid(
                GridCells.Fixed(6), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(start = Space.margin, end = Space.margin, bottom = Size.fab + Space.s26 * 2),
                horizontalArrangement = Arrangement.spacedBy(Space.s16), verticalArrangement = Arrangement.spacedBy(Space.s20),
            ) {
                if (!filtering) {
                    item(key = "hero", span = { GridItemSpan(6) }) {
                        Column {
                            Spacer(Modifier.height(Space.s10))
                            if (plan != null) ExamHero(plan) { nav.push(Route.Review(ReviewMode.Exam)) }
                            else if (today.dueNow > 0) DueHero(active.filter { it.due <= now }.minByOrNull { it.due }!!, today) { nav.push(Route.Review(ReviewMode.Due)) }
                            Spacer(Modifier.height(Space.s20))
                            FigureStrip(listOf("${active.size}" to "在学错题", "${today.dueToday}" to "今天要复习", "${today.addedThisWeek}" to "本周新记"))
                        }
                    }
                    item(key = "shelf-head", span = { GridItemSpan(6) }) {
                        SectionHead("我的错题本", "${books.size} 本 · ${active.size} 题")
                    }
                    items(books, key = { "book:" + it.key }, span = { GridItemSpan(2) }) { b ->
                        BookCover(b) { nav.book = b.key }
                    }
                } else {
                    item(key = "results-head", span = { GridItemSpan(6) }) {
                        Column {
                            val from = shown.map { Shelf.keyOf(it, repo.subjects) }.distinct().size
                            SectionHead(if (qf.query.isNotBlank()) "搜索结果" else "筛选结果", "${shown.size} 题" + if (from > 0) " · 来自 $from 本" else "")
                            TextLink("清除搜索和筛选", Modifier.align(Alignment.Start)) { qf = QFilter() }
                            if (shown.isEmpty()) NoteCard("没找到", if (qf.status == 0 && list.any { it.archived }) "换个词或放宽筛选；已掌握的题在「筛选 › 掌握情况」里。" else "换个词或放宽筛选试试。", pencil = false)
                        }
                    }
                    items(shown, key = { it.id }, span = { GridItemSpan(2) }) { q ->
                        PlateCell(q, selected.contains(q.id), selecting = selected.isNotEmpty(), showSubject = true,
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
    if (list.isNotEmpty() && selected.isEmpty()) CaptureFab(Modifier.align(Alignment.BottomEnd).padding(end = Space.margin, bottom = Space.s16)) { nav.push(Route.Edit(null, camera = true)) }
    FilterSheet(sheet, { sheet = false }, list, qf, { qf = it }, shown.size)
    }
}

/** 一本错题本：书脊 + 封面（科目固定底色与线描）+ 一张贴上去的题数标签；下面写科目名和要复习几题。 */
@Composable
private fun BookCover(b: Shelf.Book, onClick: () -> Unit) {
    val c = LocalHatch.current
    val tint = if (b.unsorted) Shelf.OTHER else b.key
    val desc = "${b.key}错题本，${b.active} 题" + (if (b.due > 0) "，${b.due} 题要复习" else "") + (if (b.archived > 0) "，已掌握 ${b.archived} 题" else "")
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = desc }.press(onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(Size.plateAspect)) {
            Plate(tint, null, Modifier.fillMaxSize(), radius = Size.rHeroPlate)
            // 书脊：左边一条压暗的布条 + 两道缝线
            Box(Modifier.fillMaxHeight().width(Space.s14).clip(RoundedCornerShape(topStart = Size.rHeroPlate, bottomStart = Size.rHeroPlate)).background(LightHatch.warmInk.copy(alpha = 0.22f)))
            Box(Modifier.padding(start = Space.s14).fillMaxHeight().width(Size.hairline).background(LightHatch.ink.copy(alpha = 0.35f)))
            // 题数标签：贴纸白、微微歪着
            Sticker(Modifier.align(Alignment.TopCenter).padding(top = Space.s12, start = Space.s14).widthIn(min = Size.gridPlateW * 0.5f), tilt = -2.5f, radius = Size.rNote, pad = Space.s7) {
                HText(if (b.active == 0 && b.archived == 0) "空" else "${b.active}", Type.figure, modifier = Modifier.align(Alignment.CenterHorizontally), color = LightHatch.ink)
                HText(if (b.active == 0 && b.archived == 0) "还没题" else "道在学", Type.capsSmall, color = LightHatch.secondary, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
            if (b.due > 0) Box(Modifier.align(Alignment.TopEnd).padding(Space.s10)) { CheckMarker(Mark.Due, size = Size.statusDot * 2) }
        }
        Spacer(Modifier.height(Space.s10))
        HText(b.key, Type.itemTitle, maxLines = 1)
        Spacer(Modifier.height(Space.xs))
        val line = buildList {
            if (b.due > 0) add("${b.due} 题要复习")
            b.lastAdded?.let { add(shortDate(it) + "记") }
            if (b.archived > 0) add("已掌握 ${b.archived}")
        }.ifEmpty { listOf("点开拍第一道") }
        HText(line.joinToString(" · "), Type.capsSmall, color = if (b.due > 0) c.ink else c.secondary, maxLines = 1)
    }
}

/** 一本错题本里的题：搜索/筛选、排序、拍题默认记进这本；已掌握的题在本子里单独看。 */
@Composable
private fun NotebookView(b: Shelf.Book, list: List<Question>, logs: List<ReviewLog>, now: Long, selected: MutableList<String>) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    var qf by remember(b.key) { mutableStateOf(QFilter()) }
    var sort by rememberSaveable(b.key) { mutableIntStateOf(0) }
    var sheet by remember { mutableStateOf(false) }
    val mine = remember(list, b.key, repo.subjects) { Shelf.questionsOf(b.key, list, repo.subjects) }
    val shown = remember(mine, qf, sort, now) { Shelf.sort(qf.apply(mine, now), sort) }
    val filtering = qf.query.isNotBlank() || qf.sheetCount > 0
    val grid = rememberGridMemory("book:" + b.key)
    val captureSubject = if (b.unsorted) Shelf.UNSORTED else b.key

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        if (selected.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = Space.margin - Space.xs, end = Space.margin - Space.xs, top = Space.s7, bottom = Space.s12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundKey(Glyph.Back, "返回书架") { nav.book = null }
                Spacer(Modifier.width(Space.s10))
                Column(Modifier.weight(1f)) {
                    HText("错题本 · ${b.active} 题在学" + if (b.archived > 0) " · ${b.archived} 已掌握" else "", Type.caps, color = c.secondary, maxLines = 1)
                    HText(b.key, Type.screenTitle, maxLines = 1)
                }
                RoundKey(Glyph.Edit, "手动录入") { nav.push(Route.Edit(null, subject = captureSubject)) }
            }
        } else SelectionHeader(selected)

        if (b.total == 0) { EmptyNotebook(b.key) } else {
            SearchBar(qf.query, "在「${b.key}」里搜", { qf = qf.copy(query = it) }, filterCount = qf.sheetCount) { sheet = true }
            LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(start = Space.margin, end = Space.margin, bottom = Size.fab + Space.s26 * 2),
                horizontalArrangement = Arrangement.spacedBy(Space.s16), verticalArrangement = Arrangement.spacedBy(Space.s20),
            ) {
                item(key = "tabs", span = { GridItemSpan(3) }) {
                    TextTabs(Shelf.sorts, sort, Modifier.padding(top = Space.xs), edge = Space.none) { sort = it }
                }
                item(key = "head", span = { GridItemSpan(3) }) {
                    Column {
                        val archivedView = qf.status == 1
                        SectionHead(
                            when { archivedView -> "已掌握"; filtering -> "筛选结果"; else -> "在学的题" },
                            "${shown.size} 题" + if (qf.status == 0) " · ${shown.count { it.due <= now }} 题要复习" else "",
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!archivedView && b.due > 0 && !filtering) { TextLink("复习这本的 ${b.due} 题") { nav.push(Route.Review(ReviewMode.Book(b.key))) }; Spacer(Modifier.width(Space.s20)) }
                            if (!archivedView && b.archived > 0) TextLink("已掌握 ${b.archived} 题") { qf = qf.copy(status = 1) }
                            if (archivedView) TextLink("回到在学的题") { qf = qf.copy(status = 0) }
                            if (filtering && !archivedView) TextLink("清除搜索和筛选") { qf = QFilter() }
                        }
                        if (shown.isEmpty()) NoteCard(
                            if (filtering) "没找到" else "这本都掌握了",
                            if (filtering) "换个词或放宽筛选试试。" else "在学的题都收起来了。拍一道新的，或者看看已掌握的。",
                            pencil = false,
                        )
                    }
                }
                items(shown, key = { it.id }) { q ->
                    PlateCell(q, selected.contains(q.id), selecting = selected.isNotEmpty(), showSubject = b.unsorted,
                        onLong = { if (!selected.contains(q.id)) selected.add(q.id) },
                    ) {
                        if (selected.isNotEmpty()) { if (selected.contains(q.id)) selected.remove(q.id) else selected.add(q.id) }
                        else nav.push(Route.Detail(q.id))
                    }
                }
            }
        }
    }
    if (b.total > 0 && selected.isEmpty()) CaptureFab(Modifier.align(Alignment.BottomEnd).padding(end = Space.margin, bottom = Space.s16)) { nav.push(Route.Edit(null, camera = true, subject = captureSubject)) }
    FilterSheet(sheet, { sheet = false }, mine, qf, { qf = it }, shown.size)
    }
}

@Composable
private fun SearchBar(value: String, placeholder: String, onValue: (String) -> Unit, filterCount: Int, onFilter: () -> Unit) {
    val c = LocalHatch.current
    val focus = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = Space.margin - Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).defaultMinSize(minHeight = Size.touch).clip(Radius.full).background(c.sheet)
                .border(Size.hairline, c.hairline, Radius.full).press { runCatching { focus.requestFocus() } }
                .padding(start = Space.s14, end = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.Search, tint = c.secondary)
            Spacer(Modifier.width(Space.s10))
            Box(Modifier.weight(1f).padding(vertical = Space.s10)) {
                if (value.isEmpty()) HText(placeholder, Type.aside, color = c.faint, maxLines = 1)
                BasicTextField(value, onValue, singleLine = true, textStyle = Type.rowTitle.copy(color = c.ink), cursorBrush = SolidColor(c.ink),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "搜索" })
            }
            if (value.isNotEmpty()) RoundKey(Glyph.Close, "清空搜索") { onValue("") }
        }
        Spacer(Modifier.width(Space.xs))
        Box {
            RoundKey(Glyph.Filter, if (filterCount > 0) "筛选（已选 $filterCount 项）" else "筛选", onClick = onFilter)
            if (filterCount > 0) Box(Modifier.align(Alignment.TopEnd).padding(Space.s7)) { CheckMarker(Mark.Due, size = Size.statusDot * 2) }
        }
    }
}

/** 首页主按钮：墨色胶囊「拍错题」，浮在右下角，点一下直接开相机。 */
@Composable
fun CaptureFab(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalHatch.current
    Row(
        modifier.height(Size.fab).warmShadow(Size.fab / 2).clip(Radius.full).background(c.ink)
            .semantics { contentDescription = "拍错题" }.press(haptic = true, onClick = onClick)
            .padding(start = Space.s18, end = Space.s24),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(Glyph.Camera, tint = c.onInk, size = Size.tabIcon)
        Spacer(Modifier.width(Space.s10))
        HText("拍错题", Type.button, color = c.onInk)
    }
}

/** 筛选 sheet：错因、标签、日期、掌握状态（科目就是书架上的本子）。改动即时生效。 */
@Composable
private fun FilterSheet(
    visible: Boolean, onDismiss: () -> Unit, all: List<Question>,
    qf: QFilter, onChange: (QFilter) -> Unit, count: Int,
) {
    val c = LocalHatch.current
    val tags = remember(all) { all.flatMap { it.tagList }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(30) }
    val dates = listOf(0 to "全部", 7 to "近 7 天", 30 to "近 30 天", -30 to "30 天以前")
    val status = listOf("还在学", "已掌握", "全部")
    BottomSheet(visible, onDismiss, "筛选") {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
            HText("错因", Type.caps, color = c.secondary)
            ChipRow(ErrorCause.all, qf.causes) { x -> onChange(qf.copy(causes = if (x in qf.causes) qf.causes - x else qf.causes + x)) }
            if (tags.isNotEmpty()) {
                HText("标签", Type.caps, color = c.secondary)
                ChipRow(tags, qf.tags) { x -> onChange(qf.copy(tags = if (x in qf.tags) qf.tags - x else qf.tags + x)) }
            }
            HText("记录日期", Type.caps, color = c.secondary)
            ChipRow(dates.map { it.second }, setOf(dates.first { it.first == qf.days }.second)) { l -> onChange(qf.copy(days = dates.first { it.second == l }.first)) }
            HText("掌握情况", Type.caps, color = c.secondary)
            ChipRow(status, setOf(status[qf.status.coerceIn(0, 2)])) { l -> onChange(qf.copy(status = status.indexOf(l))) }
            Spacer(Modifier.height(Space.s14))
        }
        Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s12)) {
            PrimaryButton("看 $count 题") { onDismiss() }
            if (qf.sheetCount > 0) TextLink("清除筛选", Modifier.align(Alignment.CenterHorizontally)) { onChange(QFilter(query = qf.query)) }
        }
    }
}

@Composable
private fun PlateCell(q: Question, picked: Boolean, selecting: Boolean, showSubject: Boolean, onLong: () -> Unit, onClick: () -> Unit) {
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
        HText((if (showSubject) "${q.subject} · " else "") + (if (q.archived) "已掌握" else if (reps == 0) "还没复习" else "复习 $reps 次"), Type.capsSmall, color = c.secondary, maxLines = 1)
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
                    LiveLabel("今天要复习 · 还有 ${t.dueNow} 题")
                    Spacer(Modifier.height(Space.xs))
                    HText(q.title, Type.screenTitle, maxLines = 1)
                    HText("点这张卡，从这道开始复习 →", Type.aside, color = c.secondary, maxLines = 1)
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

/** 空状态：[book] 为 null = 一道题都没有；否则是某本还空着的错题本（拍的题默认记进这本）。 */
@Composable
private fun EmptyNotebook(book: String?) {
    val nav = LocalNav.current
    val subject = book?.let { if (it == Shelf.UNSORTED) Shelf.UNSORTED else it }
    Column(Modifier.fillMaxSize().padding(horizontal = Space.margin), verticalArrangement = Arrangement.Center) {
        Doodle(if (book == null) Art.Ruler else Subjects.art(book), Modifier.size(Size.doodle * 2).align(Alignment.CenterHorizontally), tilt = Size.doodleTilt / 4)
        Spacer(Modifier.height(Space.s26))
        if (book == null) NoteCard("第一页", "还没有错题。拍下今天做错的那道，框住题目，文字会自动认出来。")
        else NoteCard("这本还空着", "「$book」还没有错题。拍下做错的那道，会直接记进这本。")
        Spacer(Modifier.height(Space.s26))
        PrimaryButton("拍第一道错题") { nav.push(Route.Edit(null, camera = true, subject = subject)) }
        TextLink("不拍照，手动输入", Modifier.align(Alignment.CenterHorizontally)) { nav.push(Route.Edit(null, subject = subject)) }
    }
}
