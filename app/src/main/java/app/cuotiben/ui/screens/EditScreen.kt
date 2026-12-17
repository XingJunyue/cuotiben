package app.cuotiben.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import app.cuotiben.data.AiSuggestion
import app.cuotiben.data.Draft
import app.cuotiben.data.ErrorCause
import app.cuotiben.data.QImage
import app.cuotiben.ocr.Ocr
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import app.cuotiben.sync.HttpError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 识字结果填进对应的栏：空栏直接填，非空就接在后面。 */
fun fillOcr(d: Draft, group: String, text: String): Draft {
    fun merge(old: String) = if (old.isBlank()) text else old.trimEnd() + "\n" + text
    return when (group) {
        QImage.MINE -> d.copy(wrongAnswer = merge(d.wrongAnswer))
        QImage.ANS -> d.copy(correctAnswer = merge(d.correctAnswer))
        else -> d.copy(text = merge(d.text))
    }
}

private fun fieldName(group: String) = when (group) { QImage.MINE -> "我的错解"; QImage.ANS -> "正确答案"; else -> "题目" }

/**
 * 记题 / 编辑。拍照流程一气呵成：拍（或相册/分享进来）→ 裁剪旋转 → 自动识字填进对应栏 → 一排错因标签 → 保存。
 * [shared] = 从别的应用分享进来的图片（本地文件路径），打开后直接进裁剪。
 */
@Composable
fun EditScreen(id: String?, shared: List<String> = emptyList(), camera: Boolean = false, subject: String? = null) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf(Draft()) }
    var loaded by remember { mutableStateOf(id == null) }
    var existing by remember { mutableStateOf<List<QImage>>(emptyList()) }
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() } // 已有图片 key / 新图 uri → 缩略图
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var customSubject by remember { mutableStateOf("") }
    var showCustom by remember { mutableStateOf(false) }
    var subjectTouched by remember { mutableStateOf(false) }
    var aiSug by remember { mutableStateOf<AiSuggestion?>(null) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiErr by remember { mutableStateOf<String?>(null) }
    var aiAccepted by remember { mutableStateOf(false) }
    // 拍照流程
    var group by remember { mutableStateOf(QImage.Q) }
    val cropQueue = remember { mutableStateListOf<Uri>() }
    var ocrBusy by remember { mutableIntStateOf(0) }
    // 次要栏（错解、答案、笔记、标签、知识点）默认收起；编辑已有内容或识字填进去时自动展开
    var more by remember { mutableStateOf(false) }
    var startDraft by remember { mutableStateOf<Draft?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        if (id != null) {
            val q = repo.dao.get(id)
            if (q != null) {
                d = Draft(q.id, q.subject, q.text, q.wrongAnswer, q.correctAnswer, q.note, q.tags.replace(",", "，"), q.knowledge.replace(",", "，"),
                    subjectId = q.subjectId, errorCause = q.errorCause, keepImages = q.imageList)
                existing = q.imageList
                more = listOf(q.wrongAnswer, q.correctAnswer, q.note, q.tags, q.knowledge).any { it.isNotBlank() }
                q.imageList.forEach { img -> repo.loadThumb(q, img)?.let { thumbs[img.key] = it } }
            }
            loaded = true
        } else {
            // 从某本错题本里拍题：默认就记进那一本（「未分类」本记成「其他」，仍让 AI 自动归类）
            val book = subject?.takeIf { it.isNotBlank() && it != app.cuotiben.data.Shelf.UNSORTED }
            val s = book?.let { repo.subjectByName(it) } ?: if (book == null) repo.defaultSubject() else null
            d = when {
                s != null -> d.copy(subjectId = s.id, subject = s.name)
                book != null -> d.copy(subjectId = "", subject = book)
                subject == app.cuotiben.data.Shelf.UNSORTED -> d.copy(subjectId = repo.subjectByName("其他")?.id ?: "", subject = "其他")
                else -> d.copy(subjectId = "", subject = "其他")
            }
            if (book != null) subjectTouched = true
        }
        startDraft = d
    }
    LaunchedEffect(shared) { shared.forEach { cropQueue.add(Uri.fromFile(File(it))) } }

    var captureUri by remember { mutableStateOf<Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = captureUri
        if (ok && u != null) cropQueue.add(u)
        // 从首页「拍错题」直接进来、却没拍：回去，别留一张空表
        else if (camera && id == null && d.addImages.isEmpty() && d.text.isBlank() && cropQueue.isEmpty()) nav.pop()
    }
    fun takePhoto() {
        runCatching {
            val f = File(repo.images.captureDir, "cap_${System.currentTimeMillis()}.jpg")
            val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            captureUri = u; cameraLauncher.launch(u)
        }.onFailure { nav.say("打不开相机，可以从相册选") }
    }
    var cameraOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (camera && id == null && !cameraOpened) { cameraOpened = true; takePhoto() } }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(6)) { l -> cropQueue.addAll(l) }

    fun onCropped(uri: Uri, bmp: android.graphics.Bitmap) {
        val g = group
        d = d.copy(addImages = d.addImages + (g to uri))
        thumbs[uri.toString()] = runCatching {
            val f = maxOf(1, maxOf(bmp.width, bmp.height) / 480)
            android.graphics.Bitmap.createScaledBitmap(bmp, bmp.width / f, bmp.height / f, true).asImageBitmap()
        }.getOrElse { bmp.asImageBitmap() }
        if (Ocr.available) {
            ocrBusy++
            scope.launch {
                val text = Ocr.recognize(bmp)
                ocrBusy--
                if (text != null) { d = fillOcr(d, g, text); if (g != QImage.Q) more = true; nav.say("识别出文字，已填进「${fieldName(g)}」，可以改") }
                else nav.say("没认出文字，可以手动输入")
            }
        }
    }

    val subjectList = repo.subjects
    val subjects = subjectList.map { it.name }
    val selectedSubject = subjectList.indexOfFirst { it.id == d.subjectId }.let { if (it >= 0) it else subjects.indexOf(d.subject) }

    fun runClassify() {
        aiBusy = true; aiErr = null; aiAccepted = false
        val snapshot = d
        scope.launch {
            val r = runCatching { repo.classifyDraft(snapshot) }
            aiBusy = false
            r.onSuccess { sug ->
                aiSug = sug
                val hit = sug.subject?.let { repo.subjectByName(it) }
                if (hit != null) { d = d.copy(subjectId = hit.id, subject = hit.name); customSubject = "" }
                if (sug.knowledge.isNotEmpty() && d.knowledge.isBlank()) d = d.copy(knowledge = sug.knowledge.joinToString("，"))
                if (hit == null && sug.newSubject == null) aiErr = "AI 没判断出科目"
            }.onFailure { e ->
                aiErr = when (e) {
                    is HttpError -> e.friendly()
                    is java.io.InterruptedIOException -> "AI 超过 8 秒没回，先按当前科目保存也行"
                    else -> "AI 归类失败：" + (e.message ?: e.javaClass.simpleName).take(40)
                }
            }
        }
    }
    val kept = d.keepImages ?: existing
    val photoCount = kept.size + d.addImages.size
    val canSave = loaded && !saving && (d.text.isNotBlank() || photoCount > 0)
    val changed = startDraft != null && d != startDraft
    fun leave() { if (changed && !saving) confirmLeave = true else nav.pop() }
    androidx.activity.compose.BackHandler(enabled = cropQueue.isEmpty()) { leave() }
    fun doSave() {
        saving = true; error = null
        scope.launch {
            val auto = id == null && !subjectTouched && aiSug == null
            runCatching { repo.save(d, autoClassify = auto) }
                .onSuccess { q ->
                    nav.pop()
                    // 刚记下的题最常接着问：提示上直接带「问助手」
                    if (id == null) nav.sayAction("已记下 No. ${q.serial}", "问助手") { nav.push(Route.Detail(q.id, chat = true, autoAsk = true)) }
                    else nav.say("已保存")
                }
                .onFailure { error = "保存失败：" + (it.message ?: "未知错误"); saving = false }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().imePadding()) {
        DetailHeader(if (id == null) "记一道错题" else "编辑错题", { leave() }, Glyph.Close)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
          Column(Modifier.padding(horizontal = Space.margin)) {
            // —— 照片：拍 → 裁 → 识字 ——
            Row(verticalAlignment = Alignment.CenterVertically) {
                HText(if (photoCount == 0) "照片（拍题目，文字自动认出来）" else "照片 · 下一张拍的是", Type.caps, color = c.secondary, modifier = Modifier.weight(1f))
                if (ocrBusy > 0) { LoadingDots(); Spacer(Modifier.width(Space.s7)); HText("正在识字", Type.caps, color = c.secondary) }
            }
          }
          // 第二张起再问拍的是哪一部分（题干 / 我的解法 / 标准解答）；第一张默认就是题干
          if (photoCount > 0) TextTabs(QImage.groups.map { QImage.label(it) }, QImage.groups.indexOf(group)) { group = QImage.groups[it] }
          Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
              RoundKey(Glyph.Camera, "拍照", label = "拍照") { takePhoto() }
              Spacer(Modifier.width(Space.s12))
              RoundKey(Glyph.Image, "从相册选", label = "相册") { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
              kept.forEach { img ->
                  Spacer(Modifier.width(Space.s12))
                  Thumb(thumbs[img.key], QImage.label(img.group)) { d = d.copy(keepImages = kept.filter { it.key != img.key }) }
              }
              d.addImages.forEach { (g, u) ->
                  Spacer(Modifier.width(Space.s12))
                  Thumb(thumbs[u.toString()], QImage.label(g)) { d = d.copy(addImages = d.addImages.filter { it.second != u }) }
              }
          }
          Column(Modifier.padding(horizontal = Space.margin)) {
            LineField("题目", d.text, { d = d.copy(text = it) }, placeholder = "拍照后自动识别；也可以只写关键句")
            Spacer(Modifier.height(Space.s7))
            Row(verticalAlignment = Alignment.CenterVertically) {
                HText("科目", Type.caps, color = c.secondary, modifier = Modifier.weight(1f))
                if (repo.prefs.aiConfigured) {
                    if (aiBusy) LoadingDots() else TextLink("AI 归类") { runClassify() }
                }
                if (!showCustom) { Spacer(Modifier.width(Space.s16)); TextLink("新科目") { showCustom = true } }
            }
          }
          TextTabs(subjects, selectedSubject) { i ->
              customSubject = ""; subjectTouched = true
              d = d.copy(subjectId = subjectList[i].id, subject = subjectList[i].name)
          }
          Column(Modifier.padding(horizontal = Space.margin)) {
            val sug = aiSug
            if (sug != null || aiErr != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val hit = sug?.subject?.let { repo.subjectByName(it) }
                    if (hit != null) {
                        val chosen = d.subjectId == hit.id
                        SuggestChip(
                            if (aiAccepted && chosen) "已按 AI 建议：${hit.name}" else "AI 建议：${hit.name}",
                            active = !(aiAccepted && chosen),
                        ) { d = d.copy(subjectId = hit.id, subject = hit.name); customSubject = ""; aiAccepted = true; subjectTouched = true }
                        Spacer(Modifier.width(Space.s10))
                    }
                    val ns = sug?.newSubject
                    if (ns != null && repo.subjectByName(ns) == null) {
                        SuggestChip("新建科目 $ns") {
                            val s = repo.addSubject(ns) ?: repo.subjectByName(ns)
                            if (s != null) { d = d.copy(subjectId = s.id, subject = s.name); customSubject = ""; aiAccepted = true; subjectTouched = true; nav.say("已新建「${s.name}」") }
                        }
                    }
                    if (aiErr != null) HText(aiErr!!, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary, modifier = Modifier.weight(1f), maxLines = 2)
                }
            }
            if (showCustom) LineField("新科目", customSubject, {
                customSubject = it; subjectTouched = true
                if (it.isNotBlank()) d = d.copy(subjectId = "", subject = it.trim())
                else repo.defaultSubject()?.let { s -> d = d.copy(subjectId = s.id, subject = s.name) }
            }, placeholder = "写个名字，保存时自动新建", singleLine = true)
            Spacer(Modifier.height(Space.s7))
            HText("为什么错（可多选，可不选）", Type.caps, color = c.secondary)
            ChipRow(ErrorCause.all, d.errorCause.let { app.cuotiben.data.splitList(it) }.toSet()) { d = d.copy(errorCause = ErrorCause.toggle(d.errorCause, it)) }
            if (!more) {
                val filled = listOf(d.wrongAnswer, d.correctAnswer, d.note, d.tags, d.knowledge).count { it.isNotBlank() }
                SettingRow("补充错解、答案、笔记", if (filled > 0) "已填 $filled 项 · 点开查看" else "可选：我的错解、正确答案、笔记、标签、知识点") { more = true }
            } else {
                LineField("我的错解", d.wrongAnswer, { d = d.copy(wrongAnswer = it) }, placeholder = "当时怎么写的")
                LineField("正确答案", d.correctAnswer, { d = d.copy(correctAnswer = it) }, placeholder = "标准答案或订正；公式可写 \$x^2\$")
                LineField("笔记", d.note, { d = d.copy(note = it) }, placeholder = "为什么错、下次注意什么", style = Type.hand)
                LineField("标签", d.tags, { d = d.copy(tags = it) }, placeholder = "期中卷，第三章（逗号分隔）", singleLine = true)
                LineField("知识点", d.knowledge, { d = d.copy(knowledge = it) }, placeholder = if (repo.prefs.aiConfigured && repo.prefs.aiAutoTag) "留空则保存后自动识别" else "特征值，相似对角化", singleLine = true)
            }
            if (error != null) { Spacer(Modifier.height(Space.s10)); ErrorLine(error!!) }
            Spacer(Modifier.height(Space.s20))
          }
        }
        Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12)) {
            if (!canSave && loaded && !saving) HText("拍一张照片或写下题目就能保存", Type.aside, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.s7))
            PrimaryButton(if (id == null) "保存这道题" else "保存修改", enabled = canSave, loading = saving) { doSave() }
        }
    }
    if (confirmLeave) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirmLeave = false }, containerColor = c.sticker,
        title = { HText(if (id == null) "这道题还没保存" else "改动还没保存", Type.section) },
        text = { HText("离开的话，刚才拍的照片和写的内容都不会留下。", Type.aside, color = c.secondary) },
        confirmButton = { TextLink(if (canSave) "保存" else "继续编辑") { confirmLeave = false; if (canSave) doSave() } },
        dismissButton = { TextLink("不要了", color = c.error) { confirmLeave = false; nav.pop() } },
    )
    val next = cropQueue.firstOrNull()
    if (next != null) CropOverlay(next, QImage.label(group), cropQueue.size,
        onDone = { u, b -> cropQueue.removeAt(0); onCropped(u, b) },
        onCancel = { cropQueue.removeAt(0) })
    }
}

/** 添加页的小缩略图：下方写分组，右上角 × 移除（48dp 触控区）。 */
@Composable
private fun Thumb(bmp: ImageBitmap?, label: String, onRemove: () -> Unit) {
    val c = LocalHatch.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(Size.rowPlateW + Space.s16 + Space.s14, Size.rowPlateH + Space.s16 + Space.s14)) {
            val img = Modifier.align(Alignment.BottomStart).size(Size.rowPlateW + Space.s16, Size.rowPlateH + Space.s16).clip(Radius.plate).border(Size.hairline, c.hairline, Radius.plate)
            if (bmp != null) Image(bmp, label, contentScale = ContentScale.Crop, modifier = img)
            else Box(img, contentAlignment = Alignment.Center) { LoadingDots() }
            Box(Modifier.align(Alignment.TopEnd).size(Size.touch).semantics { contentDescription = "移除$label" }.press(onClick = onRemove), contentAlignment = Alignment.Center) {
                Box(Modifier.size(Size.check).clip(Radius.full).background(c.sticker).border(Size.hairline, c.ink, Radius.full), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.Close, size = Size.pillGlyph)
                }
            }
        }
        HText(label, Type.capsSmall, color = c.secondary, maxLines = 1)
    }
}
