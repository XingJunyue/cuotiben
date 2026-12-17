package app.cuotiben.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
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

/** 快捷芯片（一行）：显示文字 → 种类。 */
private val QUICK = listOf("举一反三" to Repo.CHAT_SIMILAR, "换种讲法" to Repo.CHAT_REPHRASE, "我懂了" to Repo.CHAT_GOTIT)

/**
 * 助手对话：从底部拉起，连续追问。自动带上题目文字、图片（开了附图时）、错答和标准答案；对话存在题目里。
 * 讲法：先思路提示 → 分步 → 关键处停下问一个小问题 → 方法与错因。
 */
@Composable
fun ChatSheet(q: Question, visible: Boolean, onDismiss: () -> Unit) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val msgs by repo.chat(q.id).collectAsState(initial = emptyList())
    val live = repo.chatLive[q.id]
    val err = repo.chatError[q.id]
    val busy = live != null
    var input by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    LaunchedEffect(msgs.size, live?.length, visible) { if (visible) scroll.animateScrollTo(scroll.maxValue) }

    BottomSheet(visible, onDismiss, "助手", fill = true, trailing = {
        if (msgs.isNotEmpty() && !busy) RoundKey(Glyph.Trash, "清空对话") { confirmClear = true }
    }) {
        if (!repo.prefs.aiConfigured) {
            Column(Modifier.padding(horizontal = Space.margin)) {
                Spacer(Modifier.height(Space.s10))
                NoteCard("还没接助手", "在「我的 › 自定义讲解」填好接口地址、密钥和模型，就能在这里一步步讲题、随时追问。", pencil = false)
                Spacer(Modifier.height(Space.s26))
                PrimaryButton("去设置") { onDismiss(); nav.stack.clear(); nav.tab = 3 }
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = Space.margin)) {
                Spacer(Modifier.height(Space.s10))
                if (msgs.isEmpty() && !busy) {
                    HText("会带上这道题的题目" + (if (q.imageList.isNotEmpty() && repo.prefs.aiVision) "、图片" else "") + "、你的错答和标准答案。先给思路，再一步步讲，关键处会停下来问你。", Type.aside, color = c.secondary)
                }
                val lastAssistant = msgs.indexOfLast { it.role == "assistant" }
                msgs.forEachIndexed { i, m ->
                    Bubble(m)
                    if (i == lastAssistant && i == msgs.lastIndex && !busy) {
                        TextLink("存进笔记", Modifier.align(Alignment.Start)) { scope.launch { repo.saveExplanation(q.id, m.content); nav.say("已存进笔记") } }
                    }
                }
                if (live != null) {
                    Spacer(Modifier.height(Space.s10))
                    if (live.isNotEmpty()) HText(live, Type.body)
                    LoadingDots(Modifier.padding(vertical = Space.s10))
                }
                if (err != null && !busy) { Spacer(Modifier.height(Space.s10)); ErrorLine(err, retry = { repo.retryChat(q.id) }) }
                Spacer(Modifier.height(Space.s14))
            }
            Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s10)) {
                if (msgs.isEmpty() && !busy) {
                    PrimaryButton("开始讲解") { repo.sendChat(q.id, "讲讲这道题", Repo.CHAT_EXPLAIN) }
                } else {
                    Hairline()
                    ChipRow(QUICK.map { it.first }, emptySet()) { label ->
                        if (!busy) repo.sendChat(q.id, label, QUICK.first { it.first == label }.second)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).padding(vertical = Space.s10)) {
                            if (input.isEmpty()) HText(if (busy) "正在回答…" else "接着问，或回答它的小问题", Type.aside, color = c.faint, maxLines = 1)
                            BasicTextField(input, { input = it }, textStyle = Type.body.copy(color = c.ink), cursorBrush = SolidColor(c.ink),
                                maxLines = 5, modifier = Modifier.fillMaxWidth())
                        }
                        RoundKey(Glyph.Send, "发送") {
                            if (!busy && input.isNotBlank()) { repo.sendChat(q.id, input); input = "" }
                        }
                    }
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
private fun Bubble(m: ChatMsg) {
    val c = LocalHatch.current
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

