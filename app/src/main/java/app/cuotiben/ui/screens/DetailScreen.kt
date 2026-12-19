package app.cuotiben.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.cuotiben.data.Analysis
import app.cuotiben.data.ErrorCause
import app.cuotiben.data.QImage
import app.cuotiben.data.Question
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.sync.HttpError
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun DetailScreen(id: String, openChat: Boolean = false, autoAsk: Boolean = false) {
    val repo = LocalRepo.current; val nav = LocalNav.current
    val qn by repo.question(id).collectAsState(initial = null)
    var loadedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(qn) { if (qn != null) loadedOnce = true }
    val q = qn
    if (q == null || q.deleted) {
        Column(Modifier.fillMaxSize()) {
            DetailHeader("错题", { nav.pop() })
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (!loadedOnce && q == null) LoadingDots()
                else NoteCard("找不到", "这道题已经删除了。", Modifier.padding(Space.margin))
            }
        }
    } else {
        DetailBody(q, openChat, autoAsk)
    }
}

/** 一张图的显示状态。 */
data class Pic(val first: QImage, val second: ImageBitmap?, val loaded: Boolean)

/** 题目的所有图片缩略图（按分组顺序）。 */
@Composable
fun rememberImages(q: Question, retry: Int = 0): List<Pic> {
    val repo = LocalRepo.current
    val v by produceState(q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.map { Pic(it, null, false) }, q.id, q.images, q.imageDriveId, retry) {
        val l = q.imageList.sortedBy { QImage.groups.indexOf(it.group) }
        value = l.map { Pic(it, repo.loadThumb(q, it), true) }
    }
    return v
}

@Composable
private fun DetailBody(q: Question, openChat: Boolean, autoAsk: Boolean = false) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val thumb = rememberThumb(q)
    var picRetry by remember { mutableStateOf(0) }
    val pics = rememberImages(q, picRetry)
    val retryPics: () -> Unit = { picRetry++ }
    var menu by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf<Int?>(null) }
    var chat by remember { mutableStateOf(openChat) }
    var chatAuto by remember { mutableStateOf(autoAsk) }
    var asking by remember { mutableStateOf(false) }
    var askStatus by remember { mutableStateOf("") }
    var tagBusy by remember { mutableStateOf(false) }
    var readBusy by remember { mutableStateOf(false) }
    var answerBusy by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val eod = Analysis.startOfDay(now) + Fsrs.DAY

    /** 笔记本里问：复制提示词；这道题不在笔记本里（或改过）才上传，然后打开笔记本。连点只走一次。 */
    fun askNotebook() {
        if (asking) return
        nav.copy(repo.askPrompt(q))
        asking = true
        askStatus = if (q.notebookSource != null && !q.notebookPending) "正在确认这道题在笔记本里…" else "正在把题放进笔记本…"
        nav.say("提示词已复制，$askStatus")
        scope.launch {
            val r = runCatching {
                repo.askAssistant(q) { p -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { if (p != askStatus) { askStatus = p; nav.say(p) } } }
            }.getOrNull()
            asking = false; askStatus = ""
            if (r == null) { nav.say("笔记本暂时连不上，提示词已复制"); return@launch }
            if (!r.busy) nav.copy(r.prompt) // 带上来源标题的提示词
            nav.say(r.message)
            if (r.busy) return@launch
            if (r.needAuth) nav.authorizeNotebook() else nav.openUrl(r.url)
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        DetailHeader("${q.subject} · No. ${q.serial}", { nav.pop() }) {
            Box {
                RoundKey(Glyph.More, "更多") { menu = true }
                DropdownMenu(menu, { menu = false }, Modifier.background(c.sticker)) {
                    // 0.5.0：「编辑」「现在复习」已在主按钮下面，菜单里不再重复
                    DropdownMenuItem({ HText(if (q.archived) "放回复习" else "已经掌握了", Type.rowTitle) }, {
                        menu = false
                        val was = q.archived
                        scope.launch { repo.setArchived(q.id, !was) }
                        if (was) nav.say("已放回复习") else nav.sayUndo("已收起，不再出现在列表和复习里") { scope.launch { repo.setArchived(q.id, false) } }
                    })
                    DropdownMenuItem({ HText("导出 PDF", Type.rowTitle) }, { menu = false; nav.push(Route.Export(listOf(q.id))) })
                    DropdownMenuItem({ HText("删除", Type.rowTitle, color = c.error) }, {
                        menu = false
                        // 不弹确认框：先藏起来、给 5 秒撤销，过了才真正删除
                        val undo = repo.deleteWithUndo(q.id, UNDO_MS)
                        nav.pop()
                        nav.sayUndo("已删除 No. ${q.serial}", undo)
                    })
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).navigationBarsPadding()) {
            Spacer(Modifier.height(Space.s12))
            Row {
                Box(Modifier.padding(top = Size.ribbonRise)) {
                    Plate(q.subject, q.serial, Modifier.size(Size.detailPlateW, Size.detailPlateH).rotate(Size.heroPlateTilt).press { if (pics.isNotEmpty()) viewer = 0 }, thumb = thumb, radius = Size.rHeroPlate)
                    if (q.due < eod && !q.archived) Ribbon(Modifier.align(Alignment.TopEnd).offset(x = -Space.s12, y = -Size.ribbonRise))
                }
                Spacer(Modifier.width(Space.s16))
                Column(Modifier.weight(1f)) {
                    HText("记于 ${shortDate(q.createdAt)}", Type.caps, color = c.secondary)
                    Spacer(Modifier.height(Space.xs))
                    HText(q.title, Type.detailTitle, maxLines = 3)
                    val sub = (q.knowledgeList + q.tagList).joinToString(" · ")
                    if (sub.isNotEmpty()) { Spacer(Modifier.height(Space.xs)); HText(sub, Type.aside, color = c.secondary, maxLines = 2) }
                    Spacer(Modifier.height(Space.s10))
                    if (q.archived) StatusPill("已掌握", Glyph.Check)
                    else if (q.due < eod) StatusPill("今天要复习")
                }
            }
            val aiNote = repo.aiNotes[q.id]
            if (aiNote != null) {
                val hit = aiNote.sug.subject?.let { repo.subjectByName(it) }
                val prev = aiNote.fromId?.let { repo.subjectById(it) }
                val ns = aiNote.sug.newSubject?.takeIf { repo.subjectByName(it) == null }
                Spacer(Modifier.height(Space.s10))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hit != null) {
                        SuggestChip(if (q.subjectId == hit.id) "AI 建议：${hit.name} ✓" else "AI 建议：${hit.name}", active = q.subjectId != hit.id) {
                            scope.launch { repo.setQuestionSubject(q.id, hit) }
                        }
                        Spacer(Modifier.width(Space.s10))
                    }
                    if (ns != null) {
                        SuggestChip("新建科目 $ns") {
                            val s = repo.addSubject(ns)
                            if (s != null) scope.launch { repo.setQuestionSubject(q.id, s); repo.aiNotes.remove(q.id); nav.say("已新建「${s.name}」并归进去") }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hit != null && prev != null && prev.id != hit.id && q.subjectId == hit.id) {
                        TextLink("改回「${prev.name}」") { scope.launch { repo.setQuestionSubject(q.id, prev); repo.aiNotes.remove(q.id) } }
                        Spacer(Modifier.width(Space.s16))
                    }
                    TextLink("知道了") { repo.aiNotes.remove(q.id) }
                }
            }
            Spacer(Modifier.height(Space.s20))
            FigureStrip(listOf("${q.reps}" to "复习次数", "${q.lapses}" to "忘记次数", (if (q.archived) "—" else relDue(q.due).removeSuffix("到期").ifEmpty { "今天" }) to "下次复习"))
            Spacer(Modifier.height(Space.s20))
            // 唯一的主操作：问助手（应用里的对话，聊过的接着聊）；笔记本是次要入口，开了才显示
            val nbOn = repo.prefs.notebookEnabled
            val chatCount by repo.chat(q.id).collectAsState(initial = emptyList())
            PrimaryButton(if (chatCount.isEmpty()) "问助手" else "接着问助手（已聊 ${chatCount.size} 条）") { chatAuto = true; chat = true }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                if (nbOn) TextLink(if (asking) askStatus.ifEmpty { "正在打开笔记本…" } else "在笔记本里问") { askNotebook() }
                TextLink("编辑") { nav.push(Route.Edit(q.id)) }
                TextLink("现在复习") { nav.push(Route.Review(ReviewMode.Single(q.id))) }
            }


            // —— 错因（一行芯片，点一下切换）——
            SectionHead("为什么错", if (q.causeList.isEmpty()) "点一下标上" else null)
            ChipRow(ErrorCause.all, q.causeList.toSet()) { cause -> scope.launch { repo.setCauses(q.id, ErrorCause.toggle(q.errorCause, cause)) } }

            // —— 图片：题干 / 我的解法 / 标准解答 分组 ——
            if (q.imageList.isNotEmpty()) {
                for (g in QImage.groups) {
                    val group = pics.withIndex().filter { it.value.first.group == g }
                    if (group.isEmpty()) continue
                    SectionHead(QImage.label(g) + "图", if (group.size > 1) "${group.size} 张" else null)
                    if (group.size == 1) {
                        val (idx, p) = group[0]
                        PhotoTile(p, Modifier.fillMaxWidth().heightIn(max = Size.photoMax), ContentScale.FillWidth, onRetry = retryPics) { viewer = idx }
                    } else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s10)) {
                        group.forEach { (idx, p) -> PhotoTile(p, Modifier.size(Size.detailPlateW, Size.detailPlateH), onRetry = retryPics) { viewer = idx } }
                    }
                }
            }
            // 0.5.1：有图、文字栏还空着、模型能看图 → 一个小入口让 AI 读图补上（只补空栏）
            if (repo.prefs.aiConfigured && repo.prefs.aiVision && app.cuotiben.data.Repo.needsTexts(q)) {
                Spacer(Modifier.height(Space.s10))
                if (readBusy) LoadingDots(Modifier.padding(vertical = Space.s10))
                else TextLink("AI 识题") {
                    readBusy = true
                    scope.launch {
                        val r = runCatching { repo.readQuestion(q.id) }
                        readBusy = false
                        nav.say(r.fold({ if (it > 0) "已把图上的文字补进 $it 栏，可以改" else "没读出文字" }, { (it as? HttpError)?.friendly() ?: "识题失败" }))
                    }
                }
            }
            if (q.text.isNotBlank()) { SectionHead("题目"); RichText(q.text) }
            if (q.wrongAnswer.isNotBlank()) { SectionHead("我的错解"); RichText(q.wrongAnswer, color = c.warmInk) }
            if (q.correctAnswer.isNotBlank()) {
                // AI 给的参考答案带一个小标记；用户改过答案标记就没了
                SectionHead("正确答案", if (q.aiAnswer) "AI 参考答案" else null); RichText(q.correctAnswer)
            } else if (repo.canAiAnswer(q)) {
                // 0.5.3：没有答案时一个小入口，让 AI 给一份参考答案
                Spacer(Modifier.height(Space.s10))
                if (answerBusy) LoadingDots(Modifier.padding(vertical = Space.s10))
                else TextLink("让 AI 给答案") {
                    answerBusy = true
                    scope.launch {
                        val r = runCatching { repo.aiAnswer(q.id) }
                        answerBusy = false
                        nav.say(r.fold({ if (it) "已填上参考答案，记得核对" else "AI 没给出答案" }, { (it as? HttpError)?.friendly() ?: "没拿到答案" }))
                    }
                }
            }
            SectionHead("知识点", if (q.knowledgeList.isEmpty()) "未标注" else "${q.knowledgeList.size} 个")
            if (q.knowledgeList.isNotEmpty()) HText(q.knowledgeList.joinToString("、"), Type.rowTitle)
            if (repo.prefs.aiConfigured) {
                if (tagBusy) LoadingDots(Modifier.padding(vertical = Space.s10))
                else TextLink(if (q.knowledgeList.isEmpty()) "自动识别知识点" else "再识别一次") {
                    tagBusy = true
                    scope.launch {
                        val r = runCatching { repo.autoTag(q.id) }
                        tagBusy = false
                        nav.say(r.fold({ if (it.isEmpty()) "没识别出知识点" else "识别到：" + it.joinToString("、") }, { (it as? HttpError)?.friendly() ?: "识别失败" }))
                    }
                }
            }
            if (q.note.isNotBlank()) {
                if (Rich.needs(q.note)) { SectionHead("我的笔记"); RichText(q.note) }
                else { Spacer(Modifier.height(Space.s26)); NoteCard("我的笔记", q.note) }
            }
            if (q.similar.isNotBlank()) {
                SectionHead("举一反三")
                RichText(q.similar)
            }
            if (q.assistant.isNotBlank()) { SectionHead("助手回答"); RichText(q.assistant) }
            Spacer(Modifier.height(Space.s26))
            HText(
                // 下次复习已在上面的数字条里，这里只写同步状态
                (if (q.dirty) "待同步" else "已同步") + (if (q.notebookPending) " · 笔记本待上传" else if (q.notebookSource != null) " · 已在笔记本" else ""),
                Type.caps, color = c.secondary,
            )
            Spacer(Modifier.height(Space.s26))
        }
    }
    ChatSheet(q, chat, autoStart = chatAuto, onNotebook = if (repo.prefs.notebookEnabled) ({ chat = false; askNotebook() }) else null) { chat = false; chatAuto = false }
    }

    viewer?.let { start -> ImageViewer(pics.map { QImage.label(it.first.group) to it.second }, start) { viewer = null } }
}

/** 一张照片：没加载到时显示状态文字。 */
@Composable
fun PhotoTile(p: Pic, modifier: Modifier, scale: ContentScale = ContentScale.Crop, onRetry: (() -> Unit)? = null, onClick: () -> Unit) {
    val c = LocalHatch.current; val repo = LocalRepo.current; val nav = LocalNav.current
    val bmp = p.second; val img = p.first
    if (bmp != null) {
        Image(bmp, QImage.label(img.group), contentScale = scale,
            modifier = modifier.clip(Radius.plate).border(Size.hairline, c.hairline, Radius.plate).press(onClick = onClick))
    } else {
        // 本机没有这张图：说清楚为什么取不到，并能点一下处理（同步没连上 → 去同步设置；否则重试）
        val p0 = repo.prefs
        val notConnected = img.driveId != null && (!p0.syncReady || p0.syncError.isNotEmpty())
        val msg = when {
            img.driveId == null -> "照片还在等待上传"
            !p0.syncReady -> "照片在云端，同步还没连上，点一下去设置"
            p0.syncError.isNotEmpty() -> "取不到照片：${p0.syncError}，点一下处理"
            else -> "照片没取回来，点一下重试"
        }
        val tap: (() -> Unit)? = when {
            !p.loaded || img.driveId == null -> null
            notConnected -> ({ nav.push(Route.Settings("sync")) })
            else -> onRetry
        }
        Box(modifier.clip(Radius.plate).border(Size.hairline, c.hairline, Radius.plate).let { if (tap != null) it.press(onClick = tap) else it }.padding(Space.s12), contentAlignment = Alignment.Center) {
            if (!p.loaded) LoadingDots()
            else HText(msg, Type.aside, color = c.secondary)
        }
    }
}
