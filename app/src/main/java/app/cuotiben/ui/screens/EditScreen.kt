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
import app.cuotiben.data.Draft
import app.cuotiben.data.Subjects
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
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
    val all by repo.questions.collectAsState(initial = emptyList())

    LaunchedEffect(id) {
        if (id != null) {
            val q = repo.dao.get(id)
            if (q != null) {
                d = Draft(q.id, q.subject, q.text, q.wrongAnswer, q.correctAnswer, q.note, q.tags.replace(",", "，"), q.knowledge.replace(",", "，"))
                existingThumb = repo.loadThumb(q)
            }
            loaded = true
        } else {
            // 新题默认沿用上一次的学科
            all.firstOrNull()?.let { d = d.copy(subject = it.subject) }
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

    val subjects = remember(all) { (Subjects.defaults + all.map { it.subject }).distinct() }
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
            HText("学科", Type.caps, color = c.secondary)
          }
          TextTabs(subjects, if (d.subject in subjects) subjects.indexOf(d.subject) else -1) { customSubject = ""; d = d.copy(subject = subjects[it]) }
          Column(Modifier.padding(horizontal = Space.margin)) {
            LineField("其他学科", customSubject, { customSubject = it; if (it.isNotBlank()) d = d.copy(subject = it.trim()) }, placeholder = "不在上面？写在这里", singleLine = true)
            LineField("题目", d.text, { d = d.copy(text = it) }, placeholder = "抄下题干；有照片也可以只写关键句")
            LineField("我的错解", d.wrongAnswer, { d = d.copy(wrongAnswer = it) }, placeholder = "当时怎么写的")
            LineField("正确答案", d.correctAnswer, { d = d.copy(correctAnswer = it) }, placeholder = "标准答案或订正")
            LineField("笔记", d.note, { d = d.copy(note = it) }, placeholder = "为什么错、下次注意什么", style = Type.hand)
            LineField("标签", d.tags, { d = d.copy(tags = it) }, placeholder = "粗心，计算，期中卷（逗号分隔）", singleLine = true)
            LineField("知识点", d.knowledge, { d = d.copy(knowledge = it) }, placeholder = if (repo.prefs.aiConfigured && repo.prefs.aiAutoTag) "留空则保存后自动识别" else "一元二次方程，判别式", singleLine = true)
            if (error != null) { Spacer(Modifier.height(Space.s10)); ErrorLine(error!!) }
            Spacer(Modifier.height(Space.s20))
          }
        }
        Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12)) {
            if (!canSave && loaded && !saving) HText("写下题目或拍一张照片就能保存", Type.aside, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.s7))
            PrimaryButton("保存", enabled = canSave, loading = saving) {
                saving = true; error = null
                scope.launch {
                    runCatching { repo.save(d) }
                        .onSuccess { q -> nav.say(if (id == null) "已记下 No. ${q.serial}" else "已保存"); nav.pop() }
                        .onFailure { error = "保存失败：" + (it.message ?: "未知错误"); saving = false }
                }
            }
        }
    }
}
