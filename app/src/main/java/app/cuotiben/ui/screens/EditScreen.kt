package app.cuotiben.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.cuotiben.data.AiSuggestion
import app.cuotiben.data.Draft
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import app.cuotiben.sync.HttpError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun EditScreen(id: String?) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var d by remember { mutableStateOf(Draft()) }
    var loaded by remember { mutableStateOf(id == null) }
    var existingThumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var newThumb by remember { mutableStateOf<ImageBitmap?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var customSubject by remember { mutableStateOf("") }
    // 用户自己点过科目（或新建）→ 保存后不再让 AI 改
    var subjectTouched by remember { mutableStateOf(false) }
    var aiSug by remember { mutableStateOf<AiSuggestion?>(null) }
    var aiBusy by remember { mutableStateOf(false) }
    var aiErr by remember { mutableStateOf<String?>(null) }
    var aiAccepted by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        if (id != null) {
            val q = repo.dao.get(id)
            if (q != null) {
                d = Draft(q.id, q.subject, q.text, q.wrongAnswer, q.correctAnswer, q.note, q.tags.replace(",", "，"), q.knowledge.replace(",", "，"), subjectId = q.subjectId)
                existingThumb = repo.loadThumb(q)
            }
            loaded = true
        } else {
            // 新题默认沿用上一次用的科目（AI 归类会再改）
            val s = repo.defaultSubject()
            if (s != null) d = d.copy(subjectId = s.id, subject = s.name) else d = d.copy(subjectId = "", subject = "其他")
        }
    }

    fun preview(uri: Uri) {
        scope.launch {
            newThumb = withContext(Dispatchers.IO) {
                runCatching {
                    val o = BitmapFactory.Options().apply { inSampleSize = 4 }
                    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }?.asImageBitmap()
                }.getOrNull()
            }
            if (newThumb == null) error = "这张图片打不开，换一张试试"
        }
    }

    var captureUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = captureUri
        if (ok && u != null) { d = d.copy(newImage = u, removeImage = false); preview(u) }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) { d = d.copy(newImage = u, removeImage = false); preview(u) }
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
    val shownThumb = newThumb ?: if (d.removeImage) null else existingThumb
    val canSave = loaded && !saving && (d.text.isNotBlank() || shownThumb != null)

    Column(Modifier.fillMaxSize().imePadding()) {
        DetailHeader(if (id == null) "记一道错题" else "编辑错题", { nav.pop() }, Glyph.Close)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
          Column(Modifier.padding(horizontal = Space.margin)) {
            // —— 照片 ——
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(Size.heroPlateCompactW, Size.heroPlateCompactH)) {
                    Plate(d.subject, null, Modifier.fillMaxSize().rotate(Size.heroPlateTilt), thumb = shownThumb)
                }
                Spacer(Modifier.width(Space.s20))
                Column(Modifier.weight(1f)) {
                    HText("题目照片", Type.caps, color = c.secondary)
                    Spacer(Modifier.height(Space.s7))
                    Row {
                        RoundKey(Glyph.Camera, "拍照", label = "拍照") {
                            val f = File(repo.images.captureDir, "cap_${System.currentTimeMillis()}.jpg")
                            val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            captureUri = u; camera.launch(u)
                        }
                        Spacer(Modifier.width(Space.s12))
                        RoundKey(Glyph.Image, "从相册选", label = "相册") { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        if (shownThumb != null) {
                            Spacer(Modifier.width(Space.s12))
                            RoundKey(Glyph.Trash, "移除照片", label = "移除") { newThumb = null; d = d.copy(newImage = null, removeImage = existingThumb != null) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.s14))
            Row(verticalAlignment = Alignment.CenterVertically) {
                HText("科目", Type.caps, color = c.secondary, modifier = Modifier.weight(1f))
                if (repo.prefs.aiConfigured) {
                    if (aiBusy) LoadingDots() else TextLink("AI 归类") { runClassify() }
                }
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
            LineField("新科目", customSubject, {
                customSubject = it; subjectTouched = true
                if (it.isNotBlank()) d = d.copy(subjectId = "", subject = it.trim())
                else repo.defaultSubject()?.let { s -> d = d.copy(subjectId = s.id, subject = s.name) }
            }, placeholder = "不在上面？写个名字，保存时自动新建", singleLine = true)
            LineField("题目", d.text, { d = d.copy(text = it) }, placeholder = "抄下题干；有照片也可以只写关键句")
            LineField("我的错解", d.wrongAnswer, { d = d.copy(wrongAnswer = it) }, placeholder = "当时怎么写的")
            LineField("正确答案", d.correctAnswer, { d = d.copy(correctAnswer = it) }, placeholder = "标准答案或订正")
            LineField("笔记", d.note, { d = d.copy(note = it) }, placeholder = "为什么错、下次注意什么", style = Type.hand)
            LineField("标签", d.tags, { d = d.copy(tags = it) }, placeholder = "粗心，计算，期中卷（逗号分隔）", singleLine = true)
            LineField("知识点", d.knowledge, { d = d.copy(knowledge = it) }, placeholder = if (repo.prefs.aiConfigured && repo.prefs.aiAutoTag) "留空则保存后自动识别" else "特征值，相似对角化", singleLine = true)
            if (error != null) { Spacer(Modifier.height(Space.s10)); ErrorLine(error!!) }
            Spacer(Modifier.height(Space.s20))
          }
        }
        Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12)) {
            if (!canSave && loaded && !saving) HText("写下题目或拍一张照片就能保存", Type.aside, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.s7))
            PrimaryButton("保存", enabled = canSave, loading = saving) {
                saving = true; error = null
                scope.launch {
                    // 新题、没自己挑科目、也没用过 AI 归类按钮 → 保存后后台归类（不等）
                    val auto = id == null && !subjectTouched && aiSug == null
                    runCatching { repo.save(d, autoClassify = auto) }
                        .onSuccess { q -> nav.say(if (id == null) "已记下 No. ${q.serial}" else "已保存"); nav.pop() }
                        .onFailure { error = "保存失败：" + (it.message ?: "未知错误"); saving = false }
                }
            }
        }
    }
}
