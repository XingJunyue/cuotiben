package app.cuotiben.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import app.cuotiben.data.Analysis
import app.cuotiben.data.Question
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.sync.HttpError
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

private enum class AiKind { Explain, Similar }

@Composable
fun DetailScreen(id: String) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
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
        return
    }
    val scope = rememberCoroutineScope()
    val thumb = rememberThumb(q)
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(false) }
    // AI 状态
    var aiKind by remember { mutableStateOf<AiKind?>(null) }
    var aiText by remember { mutableStateOf("") }
    var aiBusy by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf<String?>(null) }
    var tagBusy by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    val eod = Analysis.startOfDay(now) + Fsrs.DAY

    fun runAi(kind: AiKind) {
        aiKind = kind; aiText = ""; aiError = null; aiBusy = true
        scope.launch {
            val flow = if (kind == AiKind.Explain) repo.explain(q) else repo.similar(q)
            flow.catch { e -> aiError = (e as? HttpError)?.friendly() ?: "连接失败：${e.message ?: e.javaClass.simpleName}" }
                .collect { aiText += it }
            aiBusy = false
            if (kind == AiKind.Similar && aiError == null && aiText.isNotBlank()) { repo.saveSimilar(q.id, aiText); aiKind = null; nav.say("已存进这道题") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        DetailHeader("${q.subject} · No. ${q.serial}", { nav.pop() }) {
            Box {
                RoundKey(Glyph.More, "更多") { menu = true }
                DropdownMenu(menu, { menu = false }, Modifier.background(c.sticker)) {
                    DropdownMenuItem({ HText("编辑", Type.rowTitle) }, { menu = false; nav.push(Route.Edit(q.id)) })
                    DropdownMenuItem({ HText("单题复习", Type.rowTitle) }, { menu = false; nav.push(Route.Review(ReviewMode.Single(q.id))) })
                    DropdownMenuItem({ HText("导出 PDF", Type.rowTitle) }, { menu = false; nav.push(Route.Export(listOf(q.id))) })
                    DropdownMenuItem({ HText("删除", Type.rowTitle, color = c.error) }, { menu = false; confirmDelete = true })
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).navigationBarsPadding()) {
            Spacer(Modifier.height(Space.s12))
            Row {
                Box(Modifier.padding(top = Size.ribbonRise)) {
                    Plate(q.subject, q.serial, Modifier.size(Size.detailPlateW, Size.detailPlateH).rotate(Size.heroPlateTilt), thumb = thumb, radius = Size.rHeroPlate)
                    if (q.due < eod) Ribbon(Modifier.align(Alignment.TopEnd).offset(x = -Space.s12, y = -Size.ribbonRise))
                }
                Spacer(Modifier.width(Space.s16))
                Column(Modifier.weight(1f)) {
                    HText("记于 ${shortDate(q.createdAt)}", Type.caps, color = c.secondary)
                    Spacer(Modifier.height(Space.xs))
                    HText(q.title, Type.detailTitle, maxLines = 3)
                    val sub = (q.knowledgeList + q.tagList).joinToString(" · ")
                    if (sub.isNotEmpty()) { Spacer(Modifier.height(Space.xs)); HText(sub, Type.aside, color = c.secondary, maxLines = 2) }
                    Spacer(Modifier.height(Space.s10))
                    if (q.due < eod) StatusPill(if (q.due <= now) "现在到期" else "今天到期")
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
                    nav.say("提示词已复制，正在把这道题放进笔记本…")
                    scope.launch {
                        val r = runCatching { repo.askAssistant(q) }.getOrNull()
                        asking = false
                        if (r == null) { nav.say("笔记本暂时连不上，提示词已复制"); return@launch }
                        nav.say(r.message)
                        if (r.needAuth) nav.authorizeNotebook() else nav.openUrl(r.url)
                    }
                }
                if (repo.prefs.aiConfigured) {
                    RoundKey(Glyph.Spark, "讲解", label = "讲解") { runAi(AiKind.Explain) }
                    RoundKey(Glyph.Copy, "举一反三", label = "举一反三") { runAi(AiKind.Similar) }
                }
                RoundKey(Glyph.Edit, "编辑", label = "编辑") { nav.push(Route.Edit(q.id)) }
            }

            if (aiKind != null) {
                SectionHead(if (aiKind == AiKind.Explain) "讲解" else "举一反三", if (aiBusy) "生成中" else null)
                if (aiText.isNotEmpty()) HText(aiText, Type.body)
                if (aiBusy && aiText.isEmpty()) LoadingDots(Modifier.padding(vertical = Space.s10))
                aiError?.let { ErrorLine(it, retry = { runAi(aiKind!!) }) }
                if (!aiBusy && aiError == null && aiKind == AiKind.Explain && aiText.isNotBlank()) {
                    TextLink("存进笔记") { scope.launch { repo.saveExplanation(q.id, aiText); aiKind = null; nav.say("已存进笔记") } }
                }
            }

            if (q.hasImage) {
                SectionHead("题图")
                if (thumb != null) {
                    Image(thumb, "题目照片", contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().heightIn(max = Size.photoMax).clip(Radius.plate)
                            .border(Size.hairline, c.hairline, Radius.plate).press { zoom = true })
                } else HText(if (q.imageDriveId == null) "照片还在等待上传" else "照片在云端，联网后显示", Type.aside, color = c.secondary)
            }
            if (q.text.isNotBlank()) { SectionHead("题目"); HText(q.text, Type.body) }
            if (q.wrongAnswer.isNotBlank()) { SectionHead("我的错解"); HText(q.wrongAnswer, Type.body, color = c.warmInk) }
            if (q.correctAnswer.isNotBlank()) { SectionHead("正确答案"); HText(q.correctAnswer, Type.body) }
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
            if (q.note.isNotBlank()) { Spacer(Modifier.height(Space.s26)); NoteCard("我的笔记", q.note) }
            if (q.similar.isNotBlank() && aiKind != AiKind.Similar) {
                SectionHead("举一反三", "${q.similar.split(Regex("\\n\\s*\\n")).count { it.isNotBlank() }} 段")
                HText(q.similar, Type.body)
            }
            if (q.assistant.isNotBlank()) { SectionHead("助手回答"); HText(q.assistant, Type.body) }
            Spacer(Modifier.height(Space.s26))
            HText(
                "下次复习：" + relDue(q.due) + (if (q.notebookPending) " · 笔记本待上传" else if (q.notebookSource != null) " · 已在笔记本" else "") + if (q.dirty) " · 待同步" else " · 已同步",
                Type.caps, color = c.secondary,
            )
            Spacer(Modifier.height(Space.s26))
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        containerColor = c.sticker,
        title = { HText("删除这道错题？", Type.section) },
        text = { HText("会从云端一起删除，复习记录也会清掉。", Type.aside, color = c.secondary) },
        confirmButton = { TextLink("删除", color = c.error) { confirmDelete = false; scope.launch { repo.delete(q.id); nav.say("已删除"); nav.pop() } } },
        dismissButton = { TextLink("留着") { confirmDelete = false } },
    )
    if (zoom && thumb != null) Dialog({ zoom = false }) {
        Image(thumb, "题目照片", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().background(c.sticker).press { zoom = false })
    }
}
