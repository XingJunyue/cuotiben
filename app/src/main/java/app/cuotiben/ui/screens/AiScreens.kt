package app.cuotiben.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import app.cuotiben.data.AiChannel
import app.cuotiben.data.AiChannels
import app.cuotiben.sync.CloudError
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.launch

/*
 * 0.5.0 讲题助手设置：顶上一行「N 个渠道 · M 个模型可用」→「新对话默认」（沿用上次 / 固定默认 + 当前模型）
 * → 渠道分组列表（现在只有「自定义」，以后加「官方」一组）→ 自动帮我做。点渠道进编辑页。
 */

@Composable
fun ColumnScope.AiSettings(onPickModel: () -> Unit) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val chans = p.aiChannels
    HText("${chans.size} 个渠道 · ${p.aiUsableCount} 个模型可用", Type.capsZh, color = c.secondary)

    if (chans.isNotEmpty()) {
        SectionHead("新对话默认")
        HatchSheet {
            Spacer(Modifier.height(Space.s10))
            Segmented(listOf("沿用上次", "固定默认"), if (p.aiDefaultMode == "fixed") 1 else 0) { p.aiDefaultMode = if (it == 1) "fixed" else "last" }
            Row(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch).press(onClick = onPickModel)
                    .semantics { contentDescription = "选择模型" }.padding(horizontal = Space.s10, vertical = Space.s10),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.Spark, tint = c.secondary)
                Spacer(Modifier.width(Space.s12))
                Column(Modifier.weight(1f)) {
                    HText(p.aiModel.ifEmpty { "还没选模型" }, Type.rowTitle, maxLines = 1)
                    p.currentChannel?.let { HText(it.name.ifBlank { "未命名渠道" }, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary, maxLines = 1) }
                }
                GlyphIcon(Glyph.Chevron, tint = c.secondary)
            }
        }
        Spacer(Modifier.height(Space.s7))
        HText(if (p.aiDefaultMode == "fixed") "每次新对话都用这个模型。" else "新对话用你上次选的模型；助手页里也能换。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
    }

    SectionHead("自定义", if (chans.isEmpty()) null else "OpenAI 兼容")
    if (chans.isEmpty()) {
        HText("加一个 OpenAI 兼容接口（DeepSeek、通义千问、Kimi……），就能讲题、追问、操作 App。", Type.aside, color = c.secondary)
        Spacer(Modifier.height(Space.s16))
        PrimaryButton("添加渠道") { nav.push(Route.Channel(repo.newChannel())) }
    } else {
        HatchSheet {
            chans.forEachIndexed { i, ch ->
                if (i > 0) Hairline(Modifier.padding(start = Size.avatar + Space.s20))
                ChannelRow(ch) { nav.push(Route.Channel(ch.id)) }
            }
        }
        TextLink("添加渠道", Modifier.align(Alignment.Start)) { nav.push(Route.Channel(repo.newChannel())) }
    }

    if (p.aiConfigured) {
        SectionHead("自动帮我做")
        Toggle("新题自动归到合适的科目", "没手动选科目时才改，最多等 8 秒", p.aiAutoSubject) { p.aiAutoSubject = it }
        Toggle("自动识别知识点", "知识点没填时才识别", p.aiAutoTag) { p.aiAutoTag = it }
        Toggle("自动识别题目文字", if (p.aiVision) "保存后读图，题目、错解、答案空着才补，公式转成 LaTeX" else "当前模型不能看图，不会识别", p.aiAutoRead) { p.aiAutoRead = it }
        Toggle("没答案时自动给参考答案", "答案空着才给，标成「AI 参考答案」，不改你填的", p.aiAutoAnswer) { p.aiAutoAnswer = it }
    }
}

/** 分段切换（两三个选项）：选中的是一张贴纸白的胶囊。 */
@Composable
fun Segmented(items: List<String>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val c = LocalHatch.current
    Row(modifier.fillMaxWidth().padding(horizontal = Space.xs).clip(Radius.full).background(c.paper).padding(Space.xs)) {
        items.forEachIndexed { i, t ->
            val on = i == selected
            Box(
                Modifier.weight(1f).defaultMinSize(minHeight = Size.touch - Space.xs * 2).clip(Radius.full)
                    .then(if (on) Modifier.background(c.sticker).border(Size.hairline, c.hairline, Radius.full) else Modifier)
                    .press(role = Role.Tab) { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) { HText(t, if (on) Type.rowTitle else Type.aside, color = if (on) c.ink else c.secondary, maxLines = 1) }
        }
    }
}

/** 首字母圆标（纸色底 + 墨线，不上彩色）。 */
@Composable
fun InitialBadge(text: String) {
    val c = LocalHatch.current
    Box(Modifier.size(Size.avatar).clip(CircleShape).background(c.paper).border(Size.hairline, c.hairline, CircleShape), contentAlignment = Alignment.Center) {
        HText(text, Type.rowTitle, color = c.warmInk, align = TextAlign.Center)
    }
}

@Composable
private fun ChannelRow(ch: AiChannel, onClick: () -> Unit) {
    val repo = LocalRepo.current; val c = LocalHatch.current
    val ready = ch.ok == true && ch.usableModels.isNotEmpty() && repo.prefs.channelKey(ch.id).isNotEmpty()
    val sub = when {
        !ch.baseUrl.startsWith("http") -> "还没填地址"
        repo.prefs.channelKey(ch.id).isEmpty() -> if (repo.prefs.channelFromSync(ch.id)) "这台设备还没填密钥" else "还没填 API Key"
        ch.ok == false -> "连不上：" + ch.error.take(24)
        else -> "OpenAI 兼容 · ${ch.usableModels.size} 个模型"
    }
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch).press(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "渠道 ${ch.name.ifBlank { "未命名" }}，${if (ready) "可用" else "未就绪"}" }
            .padding(horizontal = Space.s10, vertical = Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InitialBadge(ch.initial)
        Spacer(Modifier.width(Space.s10))
        Column(Modifier.weight(1f)) {
            HText(ch.name.ifBlank { "未命名渠道" }, Type.rowTitle, maxLines = 1)
            HText(sub, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = if (ch.ok == false) c.error else c.secondary, maxLines = 1)
        }
        Box(Modifier.size(Size.statusDot).clip(CircleShape).background(if (ready) c.green else c.faint))
        Spacer(Modifier.width(Space.s10))
        GlyphIcon(Glyph.Chevron, tint = c.secondary)
    }
}

/** 编辑一个渠道：名称、Base URL（常用预设）、API Key、模型（获取列表 / 勾选 / 手动加）、能力、测试连接。 */
@Composable
fun ChannelScreen(id: String) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val scope = rememberCoroutineScope()
    val ch = p.channel(id)
    var keyDraft by remember(id) { mutableStateOf(p.channelKey(id)) }
    var showKey by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var fetchErr by remember { mutableStateOf<String?>(null) }
    var manual by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        DetailHeader("渠道", { nav.pop() })
        if (ch == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { NoteCard("找不到", "这个渠道已经删除了。", Modifier.padding(Space.margin), pencil = false) }
        } else {
            fun save(f: (AiChannel) -> AiChannel) { p.channel(id)?.let { p.upsertChannel(f(it).copy(ok = null, error = "")) } }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).imePadding()) {
                HText(ch.name.ifBlank { "新渠道" }, Type.detailTitle, maxLines = 2)
                HText("OpenAI 兼容接口", Type.aside, color = c.secondary)
                LineField("名称", ch.name, { v -> save { it.copy(name = v) } }, placeholder = "例如 DeepSeek", singleLine = true, style = Type.rowTitle)
                LineField("Base URL", ch.baseUrl, { v -> save { it.copy(baseUrl = v.trim()) } }, placeholder = "https://api.example.com/v1", singleLine = true, keyboard = KeyboardType.Uri, style = Type.rowTitle)
                ChipRow(AiChannels.presets.map { it.first }, setOfNotNull(AiChannels.presetName(ch.baseUrl))) { name ->
                    val url = AiChannels.presets.first { it.first == name }.second
                    save { it.copy(baseUrl = url, name = if (it.name.isBlank() || AiChannels.presetName(it.baseUrl) == it.name) name else it.name) }
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    LineField("API Key", keyDraft, { keyDraft = it; p.setChannelKey(id, it); save { x -> x } }, Modifier.weight(1f),
                        placeholder = "sk-…", singleLine = true, password = !showKey, style = Type.rowTitle)
                    Spacer(Modifier.width(Space.s10))
                    TextLink(if (showKey) "隐藏" else "显示") { showKey = !showKey }
                }
                HText(if (keyDraft.isEmpty() && p.channelFromSync(id)) "这台设备还没填密钥。渠道设置已从别的设备同步过来，密钥不同步，在这里填一次。" else "密钥加密保存在这台设备上，不同步，只发给这个地址。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)

                // —— 模型 ——
                SectionHead("模型", if (ch.models.isEmpty()) null else "已选 ${ch.usableModels.size} / ${ch.models.size}")
                if (fetching) Row(Modifier.padding(vertical = Space.s10), verticalAlignment = Alignment.CenterVertically) { LoadingDots(); Spacer(Modifier.width(Space.s10)); HText("正在获取模型列表…", Type.aside, color = c.secondary) }
                else TextLink(if (ch.models.isEmpty()) "获取模型列表" else "重新获取", Modifier.align(Alignment.Start)) {
                    fetching = true; fetchErr = null
                    scope.launch {
                        val r = runCatching { repo.fetchModels(id) }
                        fetching = false
                        r.onSuccess { l -> nav.say(if (l.isEmpty()) "接口没返回模型，可以手动添加" else "拿到 ${l.size} 个模型，勾上要用的") }
                            .onFailure { e -> fetchErr = (e as? CloudError)?.friendly ?: app.cuotiben.sync.AiProbe.friendly(e) }
                    }
                }
                fetchErr?.let { ErrorLine(it) }
                // 模型多时先只列已勾选的 + 前几个，「全部」展开（渐进披露）
                val shown = if (showAll || ch.models.size <= 8) ch.models else (ch.usableModels + ch.models.filter { it !in ch.usableModels }.take(8 - ch.usableModels.size.coerceAtMost(8))).distinct()
                shown.forEach { m ->
                    val on = m in ch.enabled
                    Toggle(m, null, on) { v ->
                        save { it.copy(enabled = if (v) (it.enabled + m).distinct() else it.enabled - m) }
                        if (v && p.aiModel.isEmpty()) p.selectModel(id, m)
                    }
                }
                if (!showAll && shown.size < ch.models.size) TextLink("全部 ${ch.models.size} 个", Modifier.align(Alignment.Start)) { showAll = true }
                Row(verticalAlignment = Alignment.Bottom) {
                    LineField("手动添加", manual, { manual = it }, Modifier.weight(1f), placeholder = "模型名，例如 deepseek-chat", singleLine = true, style = Type.rowTitle)
                    Spacer(Modifier.width(Space.s10))
                    TextLink("添加") {
                        val m = manual.trim()
                        if (m.isNotEmpty()) { save { it.copy(models = (it.models + m).distinct(), enabled = (it.enabled + m).distinct()) }; if (p.aiModel.isEmpty()) p.selectModel(id, m); manual = "" }
                    }
                }

                // —— 能力 ——
                SectionHead("能力", "测试连接时自动探测")
                Toggle("能看图", when (ch.vision) { true -> "讲题时附上题目照片"; false -> "只发文字"; null -> "还没测，先按能看图发" }, ch.vision != false) { v -> p.channel(id)?.let { p.upsertChannel(it.copy(vision = v)) } }
                Toggle("能调用工具", when (ch.tools) { true -> "助手可以帮你查题、记题、改题"; false -> "只聊天，不操作 App"; null -> "还没测，先按能用发" }, ch.tools != false) { v -> p.channel(id)?.let { p.upsertChannel(it.copy(tools = v)) } }

                // —— 状态 ——
                Spacer(Modifier.height(Space.s14))
                when (ch.ok) {
                    true -> LiveLabel("连接正常 · ${ch.latencyMs} ms")
                    false -> ErrorLine(ch.error.ifBlank { "连不上" })
                    null -> {}
                }
                TextLink("删除这个渠道", Modifier.align(Alignment.Start), color = c.error) {
                    val snapshot = ch; val key = p.channelKey(id)
                    p.deleteChannel(id); nav.pop()
                    nav.sayUndo("已删除渠道「${ch.name.ifBlank { "未命名" }}」") { p.upsertChannel(snapshot); p.setChannelKey(id, key) }
                }
                Spacer(Modifier.height(Space.s26))
            }
            Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s12).navigationBarsPadding()) {
                val canTest = ch.baseUrl.startsWith("http") && keyDraft.isNotBlank() && ch.usableModels.isNotEmpty()
                PrimaryButton(if (canTest) "测试连接" else if (ch.usableModels.isEmpty()) "先选一个模型" else "先填地址和 Key", enabled = canTest, loading = testing) {
                    testing = true
                    scope.launch {
                        val r = runCatching { repo.testChannel(id) }
                        testing = false
                        r.onSuccess { out -> nav.say(if (out.ok == true) "连接正常 · ${out.latencyMs} ms" else "没连上：" + out.error.take(30)) }
                            .onFailure { e -> nav.say((e as? CloudError)?.friendly ?: app.cuotiben.sync.AiProbe.friendly(e)) }
                    }
                }
            }
        }
    }
}

/** 选模型（所有渠道里勾选了的模型，按渠道分组）。 */
@Composable
fun ModelPickerSheet(visible: Boolean, onDismiss: () -> Unit) {
    val repo = LocalRepo.current; val c = LocalHatch.current
    val p = repo.prefs
    BottomSheet(visible, onDismiss, "选模型") {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).padding(bottom = Space.s16)) {
            val chans = p.aiChannels.filter { it.usableModels.isNotEmpty() }
            if (chans.isEmpty()) HText("还没有可用的模型：先在渠道里勾选模型。", Type.aside, color = c.secondary)
            val cur = p.aiSelectedRef
            chans.forEach { ch ->
                HText(ch.name.ifBlank { "未命名渠道" }, Type.caps, color = c.secondary, modifier = Modifier.padding(top = Space.s14))
                ch.usableModels.forEach { m ->
                    val on = cur == AiChannels.ref(ch.id, m)
                    Row(
                        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch).press(role = Role.RadioButton) { p.selectModel(ch.id, m); onDismiss() },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HText(m, if (on) Type.rowTitle else Type.aside, modifier = Modifier.weight(1f), maxLines = 1)
                        CheckMarker(if (on) Mark.Done else Mark.Todo)
                    }
                }
            }
        }
    }
}
