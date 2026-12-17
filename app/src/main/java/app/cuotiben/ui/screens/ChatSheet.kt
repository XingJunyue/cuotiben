package app.cuotiben.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import app.cuotiben.data.ChatMsg
import app.cuotiben.data.Question
import app.cuotiben.data.Repo
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.launch

/** 快捷芯片：显示文字 → 种类。还没聊时给「起手」几种问法；聊起来以后给追问。 */
internal val STARTERS = listOf("只给我提示" to Repo.CHAT_HINT, "我错在哪" to Repo.CHAT_MISTAKE, "举一反三" to Repo.CHAT_SIMILAR)
internal val FOLLOWUPS = listOf("没看懂，换种讲法" to Repo.CHAT_REPHRASE, "再给点提示" to Repo.CHAT_HINT, "举一反三" to Repo.CHAT_SIMILAR, "我懂了" to Repo.CHAT_GOTIT)

/**
 * 助手对话：从底部拉起，连续追问。自动带上题目文字、图片（开了附图时）、错答和标准答案；对话存在题目里，下次打开接着聊。
 * 讲法：先思路提示 → 分步 → 关键处停下问一个小问题 → 方法与错因。[onNotebook] 不为空时提供「在笔记本里问」（次要入口）。
 */
@Composable
fun ChatSheet(q: Question, visible: Boolean, autoStart: Boolean = false, onNotebook: (() -> Unit)? = null, onDismiss: () -> Unit) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val msgs by repo.chat(q.id).collectAsState(initial = emptyList())
    val live = repo.chatLive[q.id]
    val err = repo.chatError[q.id]
    val busy = live != null
    var input by rememberSaveable(q.id) { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val pendingConfirm = repo.agentConfirms[q.id]
    LaunchedEffect(msgs.size, live?.length, visible, pendingConfirm) { if (visible) scroll.animateScrollTo(scroll.maxValue) }
    // 从「问助手」进来：没聊过就直接开始讲，省一步；聊过的就停在上次的位置，接着问
    LaunchedEffect(visible, autoStart) {
        if (visible && autoStart && repo.prefs.aiConfigured && repo.chatLive[q.id] == null &&
            runCatching { repo.dao.chatFor(q.id).isEmpty() }.getOrDefault(false))
            repo.sendChat(q.id, "讲讲这道题", Repo.CHAT_EXPLAIN)
    }
    fun send(text: String, kind: String = "") { if (!busy && text.isNotBlank()) repo.sendChat(q.id, text, kind) }

    BottomSheet(visible, onDismiss, "助手 · No. ${q.serial}", fill = true, trailing = {
        if (msgs.isNotEmpty() && !busy) RoundKey(Glyph.Trash, "清空对话") { confirmClear = true }
    }) {
        // 带了什么给助手：一眼看清，不用自己再贴题
        val attached = buildList {
            add("题目")
            val n = q.imageList.size
            if (n > 0) add(if (repo.prefs.aiVision) "${minOf(n, 3)} 张图" else "图片没带（设置里可开）")
            if (q.wrongAnswer.isNotBlank()) add("我的错解")
            if (q.correctAnswer.isNotBlank()) add("正确答案")
            if (q.note.isNotBlank()) add("笔记")
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
            HText("已带上：" + attached.joinToString(" · "), Type.capsZh, color = c.secondary, modifier = Modifier.weight(1f), maxLines = 2)
            if (onNotebook != null) TextLink("在笔记本里问", onClick = onNotebook)
        }
        if (!repo.prefs.aiConfigured) {
            Column(Modifier.padding(horizontal = Space.margin)) {
                Spacer(Modifier.height(Space.s10))
                NoteCard("还没接讲题助手", "填好一个 AI 接口（地址、密钥、模型）后，就能在这里一步步讲题、随时追问。只要设置一次。", pencil = false)
                Spacer(Modifier.height(Space.s26))
                PrimaryButton("去设置讲题助手") { onDismiss(); nav.push(Route.Settings("ai")) }
                if (onNotebook != null) TextLink("先在笔记本里问", Modifier.align(Alignment.CenterHorizontally), onClick = onNotebook)
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = Space.margin)) {
                Spacer(Modifier.height(Space.s7))
                if (msgs.isEmpty() && !busy) {
                    HText("先给思路，再一步步讲，关键处会停下来问你。也可以直接打字问。", Type.aside, color = c.secondary)
                } else if (msgs.isNotEmpty()) {
                    HText("这道题的对话都留着 · 共 ${msgs.size} 条 · 接着问就行", Type.capsZh, color = c.faint)
                }
                val lastAssistant = msgs.indexOfLast { it.role == "assistant" && it.kind != Repo.CHAT_ACTION }
                msgs.forEachIndexed { i, m ->
                    Bubble(m)
                    if (i == lastAssistant && i == msgs.lastIndex && !busy) {
                        Row {
                            TextLink("存进笔记") { scope.launch { repo.saveExplanation(q.id, m.content); nav.say("已存进这道题的笔记") } }
                            Spacer(Modifier.width(Space.s16))
                            TextLink("复制") { nav.copy(m.content); nav.say("已复制") }
                        }
                    }
                }
                if (live != null) {
                    Spacer(Modifier.height(Space.s10))
                    if (live.isNotEmpty()) RichText(live)
                    if (pendingConfirm == null) LoadingDots(Modifier.padding(vertical = Space.s10))
                }
                AgentConfirmCard(q.id)
                if (err != null && !busy) { Spacer(Modifier.height(Space.s10)); ErrorLine(err, retry = { repo.retryChat(q.id) }) }
                Spacer(Modifier.height(Space.s14))
            }
            Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s10)) {
                Hairline()
                if (msgs.isEmpty() && !busy) {
                    Spacer(Modifier.height(Space.s10))
                    PrimaryButton("开始讲解") { send("讲讲这道题", Repo.CHAT_EXPLAIN) }
                    ChipRow(STARTERS.map { it.first }, emptySet()) { label -> send(label, STARTERS.first { it.first == label }.second) }
                } else {
                    ChipRow(FOLLOWUPS.map { it.first }, emptySet()) { label -> send(label, FOLLOWUPS.first { it.first == label }.second) }
                }
                // 输入框：圆角框，最多 5 行；回答时也能先打字，答完再发
                Row(verticalAlignment = Alignment.Bottom) {
                    Box(
                        Modifier.weight(1f).defaultMinSize(minHeight = Size.touch).clip(Radius.note).background(c.sticker)
                            .border(Size.hairline, c.hairline, Radius.note).padding(horizontal = Space.s12, vertical = Space.s12),
                    ) {
                        if (input.isEmpty()) HText(if (busy) "正在回答…可以先打字" else if (msgs.isEmpty()) "或者直接问：比如「第二步怎么来的」" else "接着问，或回答它的小问题", Type.aside, color = c.faint, maxLines = 1)
                        BasicTextField(input, { input = it }, textStyle = Type.body.copy(color = c.ink), cursorBrush = SolidColor(c.ink),
                            maxLines = 5, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "输入问题" })
                    }
                    Spacer(Modifier.width(Space.xs))
                    RoundKey(Glyph.Send, if (busy) "等回答完再发" else "发送") { if (!busy && input.isNotBlank()) { send(input); input = "" } }
                }
            }
        }
    }

    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, containerColor = c.sticker,
        title = { HText("清空这道题的对话？", Type.section) },
        text = { HText("已存进笔记和「举一反三」的内容不受影响。", Type.aside, color = c.secondary) },
        confirmButton = { TextLink("清空", color = c.error) { confirmClear = false; scope.launch { repo.clearChat(q.id) } } },
        dismissButton = { TextLink("留着") { confirmClear = false } },
    )
}

@Composable
internal fun Bubble(m: ChatMsg) {
    val c = LocalHatch.current
    if (m.kind == Repo.CHAT_ACTION) { ActionRow(m); return }
    if (m.role == "user") {
        Box(Modifier.fillMaxWidth().padding(vertical = Space.s7), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.widthIn(max = 280.dp).clip(Radius.note).background(c.butter).padding(horizontal = Space.s12, vertical = Space.s7)) {
                HText(m.content, Type.body, color = LightHatch.ink)
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(vertical = Space.s7)) {
            RichText(m.content)
        }
    }
}


/** 助手执行的一次操作：一行小字，能撤销的带「撤销」（如「✓ 已标为已掌握 · No. 12 · 撤销」）。 */
@Composable
private fun ActionRow(m: ChatMsg) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val canUndo = repo.actionUndos.containsKey(m.id)
    var undoing by remember(m.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xs).semantics { contentDescription = "操作记录：${m.content}" }, verticalAlignment = Alignment.CenterVertically) {
        HText("✓ " + m.content, Type.capsZh, color = c.secondary, modifier = Modifier.weight(1f, fill = false), maxLines = 3)
        if (canUndo && !undoing) {
            HText(" · ", Type.capsZh, color = c.faint)
            TextLink("撤销") {
                undoing = true
                scope.launch {
                    val ok = runCatching { repo.undoAction(m.id) }.getOrElse { false }
                    nav.say(if (ok) "已撤销" else "已经不能撤销了")
                    undoing = false
                }
            }
        }
    }
}

/** 助手要做删除 / 批量修改 / 删科目 / 恢复备份前的确认卡片：点「确定」才执行。 */
@Composable
internal fun AgentConfirmCard(chatId: String) {
    val repo = LocalRepo.current; val c = LocalHatch.current
    val p = repo.agentConfirms[chatId] ?: return
    Column(Modifier.fillMaxWidth().padding(vertical = Space.s10)) {
        Sticker(Modifier.fillMaxWidth(), radius = Size.rNote, pad = Space.s14) {
            HText("要先问你一下", Type.capsZh, color = c.secondary)
            HText(p.title, Type.rowTitle)
            if (p.detail.isNotBlank()) HText(p.detail, Type.aside, color = c.secondary)
            Spacer(Modifier.height(Space.s12))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(p.confirmLabel, Modifier.weight(1f)) { p.answer(true) }
                Spacer(Modifier.width(Space.s16))
                TextLink("取消") { p.answer(false) }
            }
        }
    }
}
