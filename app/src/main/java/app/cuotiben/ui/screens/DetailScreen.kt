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
fun DetailScreen(id: String, openChat: Boolean = false) {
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
        DetailBody(q, openChat)
    }
}

/** 一张图的显示状态。 */
data class Pic(val first: QImage, val second: ImageBitmap?, val loaded: Boolean)

/** 题目的所有图片缩略图（按分组顺序）。 */
@Composable
fun rememberImages(q: Question): List<Pic> {
    val repo = LocalRepo.current
    val v by produceState(q.imageList.sortedBy { QImage.groups.indexOf(it.group) }.map { Pic(it, null, false) }, q.id, q.images, q.imageDriveId) {
        val l = q.imageList.sortedBy { QImage.groups.indexOf(it.group) }
        value = l.map { Pic(it, repo.loadThumb(q, it), true) }
    }
    return v
}

@Composable
private fun DetailBody(q: Question, openChat: Boolean) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val thumb = rememberThumb(q)
    val pics = rememberImages(q)
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var viewer by remember { mutableStateOf<Int?>(null) }
    var chat by remember { mutableStateOf(openChat) }
    var asking by remember { mutableStateOf(false) }
    var tagBusy by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val eod = Analysis.startOfDay(now) + Fsrs.DAY

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        DetailHeader("${q.subject} · No. ${q.serial}", { nav.pop() }) {
            Box {
                RoundKey(Glyph.More, "更多") { menu = true }
                DropdownMenu(menu, { menu = false }, Modifier.background(c.sticker)) {
                    DropdownMenuItem({ HText("编辑", Type.rowTitle) }, { menu = false; nav.push(Route.Edit(q.id)) })
                    DropdownMenuItem({ HText("单题复习", Type.rowTitle) }, { menu = false; nav.push(Route.Review(ReviewMode.Single(q.id))) })
                    DropdownMenuItem({ HText(if (q.archived) "取消归档" else "标记已掌握", Type.rowTitle) }, {
                        menu = false
                        scope.launch { repo.setArchived(q.id, !q.archived); nav.say(if (q.archived) "已放回复习" else "已归档，不再出现在列表和复习里") }
                    })
                    DropdownMenuItem({ HText("导出 PDF", Type.rowTitle) }, { menu = false; nav.push(Route.Export(listOf(q.id))) })
                    DropdownMenuItem({ HText("删除", Type.rowTitle, color = c.error) }, { menu = false; confirmDelete = true })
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
                    if (q.archived) StatusPill("已归档", Glyph.Check)
                    else if (q.due < eod) StatusPill(if (q.due <= now) "现在到期" else "今天到期")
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
            FigureStrip(listOf("${q.reps}" to "复习次数", "${q.lapses}" to "遗忘次数", (if (q.reps == 0) "—" else "%.1f".format(q.difficulty)) to "难度"))
            Spacer(Modifier.height(Space.s14))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundKey(Glyph.Ask, "问助手", label = "问助手") {
                    if (asking) return@RoundKey
                    nav.copy(repo.askPrompt(q))
                    asking = true
                    nav.say(if (q.notebookSource != null && !q.notebookPending) "提示词已复制，正在打开笔记本…" else "提示词已复制，正在把这道题放进笔记本…")
                    scope.launch {
                        val r = runCatching { repo.askAssistant(q) }.getOrNull()
                        asking = false
                        if (r == null) { nav.say("笔记本暂时连不上，提示词已复制"); return@launch }
                        nav.say(r.message)
                        if (r.busy) return@launch
                        if (r.needAuth) nav.authorizeNotebook() else nav.openUrl(r.url)
                    }
                }
                RoundKey(Glyph.Spark, "对话讲题", label = "对话") { chat = true }
                RoundKey(Glyph.Edit, "编辑", label = "编辑") { nav.push(Route.Edit(q.id)) }
            }

            // —— 错因（一行芯片，点一下切换）——
            SectionHead("错因", if (q.causeList.isEmpty()) "未标" else null)
            ChipRow(ErrorCause.all, q.causeList.toSet()) { cause -> scope.launch { repo.setCauses(q.id, ErrorCause.toggle(q.errorCause, cause)) } }

            // —— 图片：题干 / 我的解法 / 标准解答 分组 ——
            if (q.imageList.isNotEmpty()) {
                for (g in QImage.groups) {
                    val group = pics.withIndex().filter { it.value.first.group == g }
                    if (group.isEmpty()) continue
                    SectionHead(QImage.label(g) + "图", if (group.size > 1) "${group.size} 张" else null)
                    if (group.size == 1) {
                        val (idx, p) = group[0]
                        PhotoTile(p, Modifier.fillMaxWidth().heightIn(max = Size.photoMax), ContentScale.FillWidth) { viewer = idx }
                    } else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s10)) {
                        group.forEach { (idx, p) -> PhotoTile(p, Modifier.size(Size.detailPlateW, Size.detailPlateH)) { viewer = idx } }
                    }
                }
            }
            if (q.text.isNotBlank()) { SectionHead("题目"); RichText(q.text) }
            if (q.wrongAnswer.isNotBlank()) { SectionHead("我的错解"); RichText(q.wrongAnswer, color = c.warmInk) }
            if (q.correctAnswer.isNotBlank()) { SectionHead("正确答案"); RichText(q.correctAnswer) }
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
                "下次复习：" + (if (q.archived) "已归档" else relDue(q.due)) + (if (q.notebookPending) " · 笔记本待上传" else if (q.notebookSource != null) " · 已在笔记本" else "") + if (q.dirty) " · 待同步" else " · 已同步",
                Type.caps, color = c.secondary,
            )
            Spacer(Modifier.height(Space.s26))
        }
    }
    ChatSheet(q, chat) { chat = false }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        containerColor = c.sticker,
        title = { HText("删除这道错题？", Type.section) },
        text = { HText("会从云端一起删除，复习记录也会清掉。", Type.aside, color = c.secondary) },
        confirmButton = { TextLink("删除", color = c.error) { confirmDelete = false; scope.launch { repo.delete(q.id); nav.say("已删除"); nav.pop() } } },
        dismissButton = { TextLink("留着") { confirmDelete = false } },
    )
    viewer?.let { start -> ImageViewer(pics.map { QImage.label(it.first.group) to it.second }, start) { viewer = null } }
}

/** 一张照片：没加载到时显示状态文字。 */
@Composable
fun PhotoTile(p: Pic, modifier: Modifier, scale: ContentScale = ContentScale.Crop, onClick: () -> Unit) {
    val c = LocalHatch.current
    val bmp = p.second; val img = p.first
    if (bmp != null) {
        Image(bmp, QImage.label(img.group), contentScale = scale,
            modifier = modifier.clip(Radius.plate).border(Size.hairline, c.hairline, Radius.plate).press(onClick = onClick))
    } else {
        Box(modifier.clip(Radius.plate).border(Size.hairline, c.hairline, Radius.plate).padding(Space.s12), contentAlignment = Alignment.Center) {
            if (!p.loaded) LoadingDots()
            else HText(if (img.driveId == null) "照片还在等待上传" else "照片在云端，联网后显示", Type.aside, color = c.secondary)
        }
    }
}
