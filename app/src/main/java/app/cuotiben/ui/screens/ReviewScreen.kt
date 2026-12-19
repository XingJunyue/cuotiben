package app.cuotiben.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import app.cuotiben.data.Analysis
import app.cuotiben.data.Question
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.fsrs.Rating
import app.cuotiben.fsrs.formatInterval
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.launch

/** 「复习」页签：今日概览 + 即将到期的步骤列表。 */
@Composable
fun ReviewTab() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val qs by repo.activeQuestions.collectAsState(initial = null)
    val logs by repo.logs.collectAsState(initial = emptyList())
    val list = qs
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(todayCaps(), "复习") { RoundKey(Glyph.Flag, "考前冲刺") { nav.push(Route.Exam) } }
        if (list == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() } } else {
            val now = remember(list, logs) { System.currentTimeMillis() }
            val t = remember(list, logs) { Analysis.today(list, logs, now) }
            val plan = remember(list, logs, repo.prefs.examsJson) { Analysis.examPlan(repo.exams, list, logs, now) }
            val plans = remember(list, logs, repo.prefs.examsJson) { Analysis.examPlans(repo.exams, list, logs, now) }
            val sod = Analysis.startOfDay(now)
            val reviewedToday = remember(logs) { logs.filter { it.at >= sod }.map { it.questionId }.toSet() }
            val upcoming = remember(list, now) { list.filter { it.due < sod + 7 * Fsrs.DAY || it.id in reviewedToday }.sortedBy { it.due }.take(30) }

            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.margin, end = Space.margin, bottom = Space.s26)) {
                item {
                    Spacer(Modifier.height(Space.s10))
                    when {
                        list.isEmpty() -> {
                            NoteCard("还没开始", "错题本还是空的。拍下一道做错的题，明天这里就会提醒你复习。")
                            Spacer(Modifier.height(Space.s26))
                            PrimaryButton("拍第一道错题") { nav.tab = 0; nav.push(Route.Edit(null, camera = true)) }
                        }
                        plan != null -> {
                            ExamStack(plans)
                            Spacer(Modifier.height(Space.s20))
                            if (plan.queue.isNotEmpty()) PrimaryButton("开始今天的冲刺") { nav.push(Route.Review(ReviewMode.Exam)) }
                            else if (plan.pool > 0) NoteCard("今天完成", "今天的冲刺目标达成了。明天继续，考前每道题都会过一遍。", pencil = false)
                            else if (t.dueNow > 0) PrimaryButton("开始复习 ${t.dueNow} 题") { nav.push(Route.Review(ReviewMode.Due)) }
                        }
                        t.dueNow > 0 -> {
                            DueHero(list.filter { it.due <= now }.minBy { it.due }, t) { nav.push(Route.Review(ReviewMode.Due)) }
                            Spacer(Modifier.height(Space.s20))
                            PrimaryButton("开始复习 ${t.dueNow} 题") { nav.push(Route.Review(ReviewMode.Due)) }
                        }
                        else -> {
                            val next = list.minByOrNull { it.due }
                            NoteCard("今天完成", "今天要复习的都做完了。" + (next?.let { "下一道${relDue(it.due).removeSuffix("到期")}要复习。" } ?: ""))
                        }
                    }
                    Spacer(Modifier.height(Space.s20))
                    FigureStrip(listOf("${t.dueToday}" to "今天要复习", "${t.reviewedToday}" to "今天已复习", (t.retention?.let { "$it%" } ?: "—") to "记得的比例"))
                    if (plan == null && list.isNotEmpty()) SettingRow("快考试了？", "加上考试日期，每天自动排好考前要过的题") { nav.push(Route.Exam) }
                    if (upcoming.isNotEmpty()) SectionHead("接下来一周", "${upcoming.size} 题")
                }
                items(upcoming, key = { it.id }) { q ->
                    val mark = when { q.id in reviewedToday && q.due > now -> Mark.Done; q.due <= now -> Mark.Due; else -> Mark.Todo }
                    StepRow(q, mark, last = q == upcoming.last()) { nav.push(Route.Detail(q.id)) }
                }
            }
        }
    }
}

@Composable
private fun StepRow(q: Question, mark: Mark, last: Boolean, onClick: () -> Unit) {
    val c = LocalHatch.current
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).press(onClick = onClick)) {
        Column(Modifier.width(Size.check), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Space.s14))
            CheckMarker(mark, size = Size.check * 0.75f)
            if (!last) Box(Modifier.width(Size.stroke).weight(1f).background(if (mark == Mark.Done) c.ink else c.hairline))
        }
        Spacer(Modifier.width(Space.s14))
        Plate(q.subject, null, Modifier.padding(vertical = Space.s7).size(Size.rowPlateW, Size.rowPlateH), small = true, radius = Size.rRowPlate)
        Spacer(Modifier.width(Space.s12))
        Column(Modifier.weight(1f).padding(vertical = Space.s12)) {
            HText(q.title, Type.rowTitle, color = if (mark == Mark.Todo) c.secondary else c.ink, maxLines = 1)
            HText("${q.subject} · No. ${q.serial}", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary, maxLines = 1)
        }
        HText(if (mark == Mark.Done) "已复习" else relDue(q.due).replace("到期", "复习"), Type.meta, color = c.secondary, modifier = Modifier.align(Alignment.CenterVertically))
    }
}

/** 一轮复习：显示题目 → 揭晓答案 → 重来 / 困难 / 良好 / 简单。 */
@Composable
fun ReviewSession(mode: ReviewMode) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val queue = remember { mutableStateListOf<String>() }
    var ready by remember { mutableStateOf(false) }
    var idx by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var againCount by remember { mutableIntStateOf(0) }
    val requeued = remember { mutableSetOf<String>() }
    val title = when (mode) {
        ReviewMode.Due -> "今日复习"; ReviewMode.Exam -> "考前冲刺"
        is ReviewMode.ExamOf -> "考前冲刺 · " + (repo.exams.firstOrNull { it.id == mode.id }?.name?.ifBlank { null } ?: "考试")
        is ReviewMode.Filter -> "专项练习 · ${mode.key}"; is ReviewMode.Single -> "复习这道题"
        is ReviewMode.Book -> "复习 · ${mode.key}"
        is ReviewMode.Ids -> "复习 · ${mode.title}"
    }

    LaunchedEffect(Unit) {
        val qs = repo.dao.all().filter { !it.archived }; val logs = repo.dao.allLogs(); val now = System.currentTimeMillis()
        val byQ = logs.groupBy { it.questionId }
        val ids = when (mode) {
            ReviewMode.Due -> qs.filter { it.due <= now }.sortedBy { it.due }.map { it.id }
            ReviewMode.Exam -> Analysis.examPlan(repo.exams, qs, logs, now)?.queue?.map { it.id } ?: emptyList()
            is ReviewMode.ExamOf -> repo.exams.firstOrNull { it.id == mode.id }?.let { Analysis.planFor(it, qs, logs, now).queue.map { q -> q.id } } ?: emptyList()
            is ReviewMode.Filter -> Analysis.groups(qs, byQ, mode.dim).firstOrNull { it.key == mode.key }?.ids?.take(30) ?: emptyList()
            is ReviewMode.Single -> listOf(mode.id)
            is ReviewMode.Book -> qs.filter { it.due <= now && app.cuotiben.data.Shelf.keyOf(it, repo.subjects) == mode.key }.sortedBy { it.due }.map { it.id }
            is ReviewMode.Ids -> qs.map { it.id }.toSet().let { have -> mode.ids.filter { it in have } }
        }
        queue.addAll(ids); ready = true
    }

    val currentId = queue.getOrNull(idx)
    val q by remember(currentId) { if (currentId == null) kotlinx.coroutines.flow.flowOf(null) else repo.question(currentId) }.collectAsState(initial = null)

    var ask by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        DetailHeader(title, { nav.pop() }, Glyph.Close)
        if (!ready) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() } } else {
            if (queue.isEmpty()) {
                Column(Modifier.padding(Space.margin)) {
                    NoteCard("没有题目", "这一组现在没有要复习的题。")
                    Spacer(Modifier.height(Space.s26)); PrimaryButton("返回") { nav.pop() }
                }
            } else if (currentId == null) {
                Column(Modifier.fillMaxSize().padding(horizontal = Space.margin), verticalArrangement = Arrangement.Center) {
                    Doodle(Art.Leaf, Modifier.size(Size.doodle * 2).align(Alignment.CenterHorizontally), tilt = Size.doodleTilt / 3)
                    Spacer(Modifier.height(Space.s20))
                    FigureStrip(listOf("${queue.distinct().size}" to "这轮题目", "$againCount" to "不会的次数", "${queue.size}" to "一共看了"))
                    Spacer(Modifier.height(Space.s26))
                    NoteCard("这一轮完成", if (againCount == 0) "一题没错，漂亮。" else "不会的题过几分钟会再出现一次，别担心。", pencil = false)
                    Spacer(Modifier.height(Space.s26))
                    PrimaryButton("完成") { nav.pop() }
                }
            } else {
            Box(Modifier.padding(horizontal = Space.margin)) {
                ThinBar(idx / queue.size.toFloat(), "第 ${idx + 1} / ${queue.size} 题", pct = "${idx * 100 / queue.size}%")
            }
            val reduce = LocalReduceMotion.current
            AnimatedContent(
                targetState = q, modifier = Modifier.weight(1f),
                transitionSpec = {
                    if (reduce) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                    else (slideInHorizontally(tween(Motion.mediumMs)) { it / 4 } + fadeIn(tween(Motion.mediumMs))) togetherWith fadeOut(tween(Motion.fastMs))
                },
                contentKey = { it?.id }, label = "card",
            ) { cur ->
                if (cur == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() }
                else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.margin, vertical = Space.s16)) {
                    ReviewCard(cur, revealed)
                }
            }
            val cur = q
            Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12, top = Space.s10)) {
                if (!revealed || cur == null) {
                    HText("先自己想一想，再看答案", Type.aside, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.s7))
                    PrimaryButton("看答案", enabled = cur != null) { revealed = true }
                }
                else {
                    val preview = remember(cur.id, cur.updatedAt) { repo.fsrs.preview(cur.card, System.currentTimeMillis()) }
                    TextLink("没看懂？问助手讲讲", Modifier.align(Alignment.CenterHorizontally)) { ask = true }
                    HText("这次做得怎么样？下面是下次复习的时间", Type.aside, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.s7))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s10)) {
                        listOf(Rating.Again to "不会", Rating.Hard to "模糊", Rating.Good to "会了", Rating.Easy to "很熟").forEach { (r, label) ->
                            RatingKey(label, formatInterval(preview[r] ?: 0), r == Rating.Good, Modifier.weight(1f)) {
                                scope.launch {
                                    repo.review(cur.id, r)
                                    if (r == Rating.Again) { againCount++; if (cur.id !in requeued) { requeued += cur.id; queue.add(cur.id) } }
                                    revealed = false; idx++
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
    // 复习中没看懂：就地问助手（盖在复习上，关掉接着评分）
    q?.let { cur -> ChatSheet(cur, ask, autoStart = true) { ask = false } }
    }
}

@Composable
private fun ReviewCard(q: Question, revealed: Boolean) {
    val c = LocalHatch.current
    val thumb = rememberThumb(q)
    Box(Modifier.fillMaxWidth().padding(top = Size.ribbonRise)) {
        Sticker(Modifier.fillMaxWidth(), pad = Space.s18) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Plate(q.subject, null, Modifier.size(Size.rowPlateW, Size.rowPlateH), small = true, radius = Size.rRowPlate)
                Spacer(Modifier.width(Space.s12))
                Column(Modifier.weight(1f)) {
                    HText("${q.subject} · No. ${q.serial}", Type.caps, color = c.secondary)
                    HText(if (q.reps == 0) "第一次复习" else "第 ${q.reps + 1} 次 · 忘过 ${q.lapses} 次", Type.aside, color = c.secondary)
                }
            }
            Spacer(Modifier.height(Space.s14))
            if (q.text.isNotBlank()) RichText(q.text, style = Type.body.copy(fontSize = Type.rowTitle.fontSize))
            if (thumb != null) {
                Spacer(Modifier.height(Space.s12))
                Image(thumb, "题目照片", contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth().heightIn(max = Size.photoMax).clip(Radius.plate).border(Size.hairline, c.hairline, Radius.plate))
            } else if (q.hasImage) HText("照片加载中…", Type.aside, color = c.secondary)
            AnimatedVisibility(revealed, enter = fadeIn() + expandVertically(), exit = fadeOut()) {
                Column {
                    Spacer(Modifier.height(Space.s14)); Hairline()
                    if (q.wrongAnswer.isNotBlank()) { Spacer(Modifier.height(Space.s12)); HText("我的错解", Type.caps, color = c.secondary); RichText(q.wrongAnswer, color = c.warmInk) }
                    Spacer(Modifier.height(Space.s12)); HText(if (q.aiAnswer && q.correctAnswer.isNotBlank()) "正确答案 · AI 参考答案" else "正确答案", Type.caps, color = c.secondary)
                    if (q.correctAnswer.isBlank()) HText("（没有填写，对照照片或笔记）", Type.body)
                    else RichText(q.correctAnswer, style = Type.body.copy(fontWeight = Type.rowTitle.fontWeight))
                    if (q.causeList.isNotEmpty()) { Spacer(Modifier.height(Space.s12)); HText("错因 · " + q.causeList.joinToString("、"), Type.caps, color = c.secondary) }
                    if (q.note.isNotBlank()) { Spacer(Modifier.height(Space.s12)); HText("笔记", Type.caps, color = c.secondary); RichText(q.note, style = Type.hand) }
                    if (q.knowledgeList.isNotEmpty()) { Spacer(Modifier.height(Space.s12)); HText("知识点 · " + q.knowledgeList.joinToString("、"), Type.caps, color = c.secondary) }
                }
            }
        }
        if (!revealed) Ribbon(Modifier.align(Alignment.TopEnd).offset(x = -Size.ribbonInset, y = -Size.ribbonRise))
    }
}

@Composable
private fun RatingKey(label: String, interval: String, primary: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalHatch.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().height(Size.primaryButton).clip(Radius.full)
                .background(if (primary) c.ink else c.sticker).border(Size.stroke, c.ink, Radius.full)
                .press(haptic = true, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { HText(label, Type.button.copy(fontSize = Type.rowTitle.fontSize), color = if (primary) c.onInk else c.ink) }
        Spacer(Modifier.height(Space.xs))
        HText(interval, Type.capsSmall, color = c.secondary, align = TextAlign.Center, maxLines = 1)
    }
}
