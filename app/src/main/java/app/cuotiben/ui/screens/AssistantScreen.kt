package app.cuotiben.ui.screens

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.FreeChat
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.ocr.Ocr
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/**
 * 「助手」栏：随时问一道题——打字，或拍/选一张题目照片（裁剪 + 本地识字），不用先记进错题本。
 * 讲明白了一键「存成错题」。下面是最近的对话（随手问 + 题目详情里问过的），点开接着聊。
 */
@Composable
fun AssistantScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cropQueue = remember { mutableStateListOf<Uri>() }
    var captureUri by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> captureUri?.let { if (ok) cropQueue.add(it) } }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) cropQueue.add(u) }
    fun takePhoto() {
        runCatching {
            val f = File(repo.images.captureDir, "ask_${System.currentTimeMillis()}.jpg")
            val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            captureUri = u; camera.launch(u)
        }.onFailure { nav.say("打不开相机，可以从相册选") }
    }
    fun pick() { runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }

    val thread = nav.thread
    val draft = nav.assistDraft
    var modelPicker by remember { mutableStateOf(false) }
    BackHandler(enabled = nav.stack.isEmpty() && cropQueue.isEmpty() && (thread != null || draft != null)) {
        if (draft != null) nav.assistDraft = null else nav.thread = null
    }
    Box(Modifier.fillMaxSize()) {
        when {
            draft != null -> DraftView(draft, onRetake = { takePhoto() })
            thread != null -> FreeThread(thread)
            else -> AssistHome(onCamera = { takePhoto() }, onGallery = { pick() }, onModel = { modelPicker = true })
        }
        ModelPickerSheet(modelPicker, { modelPicker = false })
        val next = cropQueue.firstOrNull()
        if (next != null) CropOverlay(next, "题目", 1,
            onDone = { u, bmp ->
                cropQueue.clear()
                nav.thread = null
                nav.assistDraft = AssistDraft(u, "", reading = Ocr.available)
                if (Ocr.available) scope.launch {
                    val text = Ocr.recognize(bmp)
                    val d = nav.assistDraft
                    if (d != null && d.image == u) nav.assistDraft = d.copy(text = if (d.text.isBlank()) text.orEmpty() else d.text, reading = false)
                }
            },
            onCancel = { cropQueue.removeAt(0) })
    }
}

/** 助手首页：问一道题（拍 / 相册 / 打字）+ 最近的对话。 */
@Composable
private fun AssistHome(onCamera: () -> Unit, onGallery: () -> Unit, onModel: () -> Unit) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val threadsFlow = remember { repo.threads() }
    val last by threadsFlow.collectAsState(initial = null)
    val qs by repo.questions.collectAsState(initial = emptyList())
    val byId = remember(qs) { qs.associateBy { it.id } }
    val free = repo.freeChats
    // 题目已删掉的对话不列出来
    val rows = remember(last, byId, free) { last.orEmpty().filter { FreeChat.isFree(it.questionId) || byId.containsKey(it.questionId) } }
    var input by rememberSaveable { mutableStateOf("") }
    val configured = repo.prefs.aiConfigured

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(todayCaps(), "助手") {
            if (configured) RoundKey(Glyph.Spark, "讲题助手设置") { nav.push(Route.Settings("ai")) }
        }
        LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(start = Space.margin, end = Space.margin, bottom = Space.s26)) {
            item(key = "ask") {
                Spacer(Modifier.height(Space.s10))
                if (!configured) {
                    NoteCard("还没接讲题助手", "加一个 AI 接口（DeepSeek、通义千问等），就能拍题、打字随时问，一步步讲。", pencil = false)
                    Spacer(Modifier.height(Space.s26))
                    PrimaryButton("去添加") { nav.push(Route.Settings("ai")) }
                } else {
                    Box(Modifier.fillMaxWidth().padding(top = Space.xs)) {
                        Sticker(Modifier.fillMaxWidth(), pad = Space.s16) {
                            HText("随时问 · 不用先记进错题本", Type.capsZh, color = c.secondary)
                            Spacer(Modifier.height(Space.xs))
                            HText("问一道题", Type.screenTitle)
                            HText("拍下题目，框一下，文字自动认出来；讲明白了再一键存成错题。", Type.aside, color = c.secondary)
                            Spacer(Modifier.height(Space.s14))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                PrimaryButton("拍题问", Modifier.weight(1f)) { onCamera() }
                                Spacer(Modifier.width(Space.s12))
                                RoundKey(Glyph.Image, "从相册选题目", onClick = onGallery)
                            }
                            Spacer(Modifier.height(Space.s12))
                            AskInput(input, { input = it }, "或者直接打字问：比如「∫x·eˣdx 怎么算」", busy = false) {
                                val t = input.trim()
                                if (t.isNotEmpty()) { input = ""; scope.launch { nav.thread = repo.startFreeChat("", null, t) } }
                            }
                            // 有不止一个模型可选时才露出来（渐进披露）
                            if (repo.prefs.aiChannels.sumOf { it.usableModels.size } > 1)
                                TextLink("模型：" + repo.prefs.aiModel, Modifier.align(Alignment.Start), color = c.secondary) { onModel() }
                        }
                    }
                }
                Spacer(Modifier.height(Space.s10))
                SectionHead("最近的对话", if (rows.isEmpty()) null else "${rows.size} 个 · 点开接着聊")
                if (last != null && rows.isEmpty()) HText("还没有对话。在这里问过的题、题目详情里「问助手」聊过的，都会列在这里。", Type.aside, color = c.secondary)
            }
            items(rows, key = { it.questionId }) { m ->
                val q = byId[m.questionId]
                val f = free.firstOrNull { it.id == m.questionId }
                ThreadRow(m, q, f) {
                    if (q != null) nav.push(Route.Detail(q.id, chat = true)) else nav.thread = m.questionId
                }
            }
        }
    }
}

/** 一行对话：题目对话前面是这道题的小图版，随手问前面是照片（没有照片就是铅笔）。 */
@Composable
private fun ThreadRow(m: ChatMsg, q: Question?, f: FreeChat?, onClick: () -> Unit) {
    val c = LocalHatch.current
    val repo = LocalRepo.current
    val thumb = if (q != null) rememberThumb(q) else rememberFileThumb(f?.image)
    val title = q?.title ?: FreeChat.title(f, m.content.takeIf { m.role == "user" })
    val snippet = (if (m.role == "user") "我：" else "") + plain(m.content)
    Column(Modifier.fillMaxWidth().press(onClick = onClick).semantics { contentDescription = "对话：$title" }) {
        Row(Modifier.fillMaxWidth().padding(vertical = Space.s10), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(Size.rowPlateW, Size.rowPlateH)) {
                if (q == null && thumb != null) Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(Radius.rowPlate).border(Size.hairline, c.hairline, Radius.rowPlate))
                else Plate(q?.subject ?: "其他", null, Modifier.fillMaxSize(), small = true, radius = Size.rRowPlate)
            }
            Spacer(Modifier.width(Space.s14))
            Column(Modifier.weight(1f)) {
                HText(title, Type.rowTitle, maxLines = 1)
                HText(snippet, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary, maxLines = 1)
            }
            Spacer(Modifier.width(Space.s10))
            Column(horizontalAlignment = Alignment.End) {
                HText(whenText(m.at), Type.meta, color = c.secondary)
                HText(if (q != null) "${q.subject} · No. ${q.serial}" else "随手问", Type.capsSmall, color = c.faint, maxLines = 1)
            }
        }
        Hairline(Modifier.padding(start = Size.rowPlateW + Space.s14))
    }
}

/** 拍好了、还没开问：看一眼照片和认出来的字，选一种问法。 */
@Composable
private fun DraftView(d: AssistDraft, onRetake: () -> Unit) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val thumb = rememberFileThumb(d.image?.path, d.image)
    var starting by remember { mutableStateOf(false) }
    fun start(label: String, kind: String) {
        if (starting) return
        starting = true
        scope.launch {
            val id = repo.startFreeChat(d.text, d.image, label, kind)
            nav.assistDraft = null; nav.thread = id; starting = false
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        DetailHeader("问这道题", { nav.assistDraft = null }, Glyph.Close)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
            Spacer(Modifier.height(Space.s10))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (thumb != null) Box(Modifier.rotate(-1.5f).warmShadow(Size.rNote).clip(Radius.note).background(c.sticker).padding(Space.s7)) {
                    Image(thumb, "题目照片", contentScale = ContentScale.Fit, modifier = Modifier.heightIn(max = Size.photoMax * 0.7f).clip(Radius.plate))
                } else LoadingDots()
            }
            Spacer(Modifier.height(Space.s10))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (d.reading) { LoadingDots(); Spacer(Modifier.width(Space.s7)); HText("正在识字", Type.caps, color = c.secondary) }
                Spacer(Modifier.weight(1f))
                TextLink("重拍") { onRetake() }
            }
            LineField("题目文字（自动认出来的，可以改）", d.text, { nav.assistDraft = d.copy(text = it) },
                placeholder = if (d.reading) "正在识字…" else "没认出文字也没关系，助手会看照片", style = Type.body)
            if (!repo.prefs.aiVision) HText("这个模型不能看图：只发文字，照片留着存错题用", Type.capsZh, color = c.secondary)
        }
        Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s12)) {
            Hairline()
            Spacer(Modifier.height(Space.s10))
            PrimaryButton("开始讲解", loading = starting) { start("讲讲这道题", Repo.CHAT_EXPLAIN) }
            ChipRow(STARTERS.map { it.first }, emptySet()) { label -> start(label, STARTERS.first { it.first == label }.second) }
        }
    }
}

/** 一串随手问：连续追问；答完可以一键「存成错题」。 */
@Composable
private fun FreeThread(id: String) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val msgsFlow = remember(id) { repo.chat(id) }
    val msgs by msgsFlow.collectAsState(initial = emptyList())
    val f = repo.freeChat(id)
    val live = repo.chatLive[id]
    val err = repo.chatError[id]
    val busy = live != null
    var input by rememberSaveable(id) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val thumb = rememberFileThumb(f?.image)
    val pendingConfirm = repo.agentConfirms[id]
    LaunchedEffect(msgs.size, live?.length, pendingConfirm) { scroll.animateScrollTo(scroll.maxValue) }
    fun send(text: String, kind: String = "") { if (!busy && text.isNotBlank()) repo.sendChat(id, text, kind) }

    Column(Modifier.fillMaxSize().imePadding()) {
        DetailHeader("助手 · 随手问", { nav.thread = null }) {
            // 0.5.0：不再弹确认框——删掉后给 5 秒「撤销」
            if (!busy) RoundKey(Glyph.Trash, "删除这串对话") {
                val undo = repo.deleteFreeChatWithUndo(id, UNDO_MS)
                nav.thread = null
                nav.sayUndo("已删除这串对话") { undo(); nav.thread = id }
            } else Spacer(Modifier.size(Size.touch))
        }
        // 带了什么：照片 + 题目文字
        if (f != null && (f.image != null || f.text.isNotBlank())) {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                if (thumb != null) { Image(thumb, "题目照片", contentScale = ContentScale.Crop, modifier = Modifier.size(Size.rowPlateW, Size.rowPlateH).clip(Radius.rowPlate)); Spacer(Modifier.width(Space.s12)) }
                Column(Modifier.weight(1f)) {
                    HText("已带上：" + listOfNotNull(if (f.image != null) (if (repo.prefs.aiVision) "照片" else "照片没带（模型不能看图）") else null, if (f.text.isNotBlank()) "题目文字" else null).joinToString(" · "), Type.capsZh, color = c.secondary)
                    if (f.text.isNotBlank()) HText(f.text, Type.aside, color = c.secondary, maxLines = 2)
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = Space.margin)) {
            Spacer(Modifier.height(Space.s7))
            val lastAssistant = msgs.indexOfLast { it.role == "assistant" && it.kind != Repo.CHAT_ACTION }
            msgs.forEachIndexed { i, m ->
                Bubble(m)
                if (i == lastAssistant && i == msgs.lastIndex && !busy && f != null) {
                    Spacer(Modifier.height(Space.s7))
                    PrimaryButton("存成错题", loading = saving) {
                        if (saving) return@PrimaryButton
                        saving = true
                        scope.launch {
                            runCatching { repo.saveFreeAsQuestion(id) }
                                .onSuccess { q ->
                                    nav.thread = null
                                    nav.push(Route.Detail(q.id, chat = true))
                                    nav.say("已存成 No. ${q.serial}，对话也一起带过来了")
                                }
                                .onFailure { nav.say("没存上：" + (it.message ?: "未知错误").take(40)) }
                            saving = false
                        }
                    }
                    Row(Modifier.align(Alignment.CenterHorizontally)) {
                        TextLink("复制") { nav.copy(m.content); nav.say("已复制") }
                    }
                }
            }
            if (live != null) {
                Spacer(Modifier.height(Space.s10))
                if (live.isNotEmpty()) RichText(live)
                if (pendingConfirm == null) LoadingDots(Modifier.padding(vertical = Space.s10))
            }
            AgentConfirmCard(id)
            if (err != null && !busy) { Spacer(Modifier.height(Space.s10)); ErrorLine(err, retry = { repo.retryChat(id) }) }
            if (!repo.prefs.aiConfigured) {
                Spacer(Modifier.height(Space.s10))
                NoteCard("还没接讲题助手", "加一个 AI 接口就能接着问。", pencil = false)
                TextLink("去添加") { nav.push(Route.Settings("ai")) }
            }
            Spacer(Modifier.height(Space.s14))
        }
        Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s10)) {
            Hairline()
            ChipRow(FOLLOWUPS.map { it.first }, emptySet()) { label -> send(label, FOLLOWUPS.first { it.first == label }.second) }
            AskInput(input, { input = it }, if (busy) "正在回答…可以先打字" else "接着问，或回答它的小问题", busy) {
                if (!busy && input.isNotBlank()) { send(input); input = "" }
            }
        }
    }

}

/** 输入框 + 发送键（圆角框，最多 5 行）。 */
@Composable
private fun AskInput(value: String, onValue: (String) -> Unit, placeholder: String, busy: Boolean, onSend: () -> Unit) {
    val c = LocalHatch.current
    Row(verticalAlignment = Alignment.Bottom) {
        Box(
            Modifier.weight(1f).defaultMinSize(minHeight = Size.touch).clip(Radius.note).background(c.sheet)
                .border(Size.hairline, c.hairline, Radius.note).padding(horizontal = Space.s12, vertical = Space.s12),
        ) {
            if (value.isEmpty()) HText(placeholder, Type.aside, color = c.faint, maxLines = 1)
            BasicTextField(value, onValue, textStyle = Type.body.copy(color = c.ink), cursorBrush = SolidColor(c.ink),
                maxLines = 5, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "输入问题" })
        }
        Spacer(Modifier.width(Space.xs))
        RoundKey(Glyph.Send, if (busy) "等回答完再发" else "发送", onClick = onSend)
    }
}

/** 本地照片文件的小图（列表和对话顶部用）。 */
@Composable
private fun rememberFileThumb(path: String?, uri: Uri? = null): ImageBitmap? {
    val ctx = LocalContext.current
    val v by produceState<ImageBitmap?>(null, path, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                val b = if (uri != null && uri.scheme == "content") ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    else path?.let { BitmapFactory.decodeFile(it, opts) }
                b?.asImageBitmap()
            }.getOrNull()
        }
    }
    return v
}

/** 列表里的一行摘要：去掉 Markdown / LaTeX 记号，压成一行。 */
internal fun plain(s: String): String = s.replace(Regex("\\$+"), "").replace(Regex("[#*`>_]+"), "").replace(Regex("\\s+"), " ").trim()

private fun whenText(t: Long, now: Long = System.currentTimeMillis()): String {
    val sod = app.cuotiben.data.Analysis.startOfDay(now)
    return when {
        now - t < 60_000 -> "刚刚"
        t >= sod -> SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(t))
        t >= sod - 24L * 3600 * 1000 -> "昨天"
        else -> shortDate(t)
    }
}
