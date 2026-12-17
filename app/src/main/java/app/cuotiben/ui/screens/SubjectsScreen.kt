package app.cuotiben.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import app.cuotiben.data.Subject
import app.cuotiben.data.Subjects
import app.cuotiben.data.splitList
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.launch

/** 我的 › 科目管理：增、改名、排序、删（有题时先选移到哪一门）。 */
@Composable
fun SubjectsScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    val subjects = repo.subjects
    val all by repo.questions.collectAsState(initial = emptyList())
    val counts = remember(all) { all.groupingBy { it.subjectId }.eachCount() }
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Subject?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Subject?>(null) }

    fun add() {
        val n = Subjects.norm(newName)
        if (n.isEmpty()) nav.say("先写科目名")
        else if (repo.addSubject(n) == null) nav.say("已经有「$n」了")
        else { nav.say("已添加「$n」"); newName = "" }
    }

    Column(Modifier.fillMaxSize()) {
        DetailHeader("科目", { nav.pop() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).imePadding()) {
            HText("点名字改名；箭头调整顺序（记错题时按这个顺序排）。改名不会影响已上传的笔记本。", Type.aside, color = c.secondary)
            SectionHead("我的科目", "${subjects.size} 门")
            if (subjects.isEmpty()) HText("还没有科目，在下面加一门。", Type.aside, color = c.secondary)
            subjects.forEachIndexed { i, s ->
                if (i > 0) Hairline()
                Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Plate(s.name, null, Modifier.size(Size.rowPlateW, Size.rowPlateH), small = true, radius = Size.rRowPlate)
                    Spacer(Modifier.width(Space.s12))
                    Column(Modifier.weight(1f).defaultMinSize(minHeight = Size.touch).press { renaming = s; renameText = s.name }, verticalArrangement = Arrangement.Center) {
                        HText(s.name, Type.rowTitle, maxLines = 1)
                        HText("${counts[s.id] ?: 0} 题", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
                    }
                    if (i > 0) RoundKey(Glyph.Up, "上移 ${s.name}") { repo.moveSubject(s.id, -1) } else Spacer(Modifier.size(Size.touch))
                    if (i < subjects.lastIndex) RoundKey(Glyph.Down, "下移 ${s.name}") { repo.moveSubject(s.id, 1) } else Spacer(Modifier.size(Size.touch))
                    RoundKey(Glyph.Trash, "删除 ${s.name}") { deleting = s }
                }
            }
            SectionHead("添加科目")
            LineField("新科目", newName, { newName = it }, placeholder = "例如 复变函数", singleLine = true)
            TextLink("添加", Modifier.align(Alignment.Start)) { add() }
            Spacer(Modifier.height(Space.s26))
        }
    }

    val r = renaming
    if (r != null) AlertDialog(
        onDismissRequest = { renaming = null }, containerColor = c.sticker,
        title = { HText("改名", Type.section) },
        text = { LineField("科目名", renameText, { renameText = it }, singleLine = true) },
        confirmButton = {
            TextLink("保存") {
                val target = renameText
                scope.launch {
                    val ok = repo.renameSubject(r.id, target)
                    if (ok) { renaming = null; nav.say("已改名") } else nav.say(if (Subjects.norm(target).isEmpty()) "名字不能为空" else "已经有同名科目了")
                }
            }
        },
        dismissButton = { TextLink("取消") { renaming = null } },
    )

    val d = deleting
    if (d != null) {
        val n = counts[d.id] ?: 0
        val others = subjects.filter { it.id != d.id }
        AlertDialog(
            onDismissRequest = { deleting = null }, containerColor = c.sticker,
            title = { HText("删除「${d.name}」？", Type.section) },
            text = {
                Column {
                    if (n == 0) HText("这门还没有错题，可以直接删除。", Type.aside, color = c.secondary)
                    else if (others.isEmpty()) HText("这门有 $n 道题，而且没有别的科目可以移过去。先添加一门再删。", Type.aside, color = c.secondary)
                    else {
                        HText("这门有 $n 道题，先选移到哪一门：", Type.aside, color = c.secondary)
                        Spacer(Modifier.height(Space.s10))
                        others.forEach { o ->
                            SettingRow("移到「${o.name}」并删除", null) {
                                scope.launch {
                                    val ok = repo.deleteSubject(d.id, o.id)
                                    deleting = null
                                    nav.say(if (ok) "已把 $n 题移到「${o.name}」，删除了「${d.name}」" else "没删成，请再试一次")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (n == 0) TextLink("删除", color = c.error) {
                    scope.launch { val ok = repo.deleteSubject(d.id); deleting = null; nav.say(if (ok) "已删除「${d.name}」" else "这门有题，没删") }
                } else TextLink("取消") { deleting = null }
            },
            dismissButton = { if (n == 0) TextLink("留着") { deleting = null } },
        )
    }
}

/** 全新安装时的一次性课程勾选。 */
@Composable
fun SubjectSetupOverlay() {
    val repo = LocalRepo.current; val c = LocalHatch.current
    val picked = remember { mutableStateListOf<String>() }
    var extra by remember { mutableStateOf("") }
    val extras = splitList(extra)
    val canGo = picked.isNotEmpty() || extras.isNotEmpty()
    Box(
        Modifier.fillMaxSize().background(c.paper)
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
                Spacer(Modifier.height(Space.s26))
                HText("欢迎", Type.caps, color = c.secondary)
                HText("这学期有哪些课？", Type.screenTitle)
                Spacer(Modifier.height(Space.s7))
                HText("勾上要记错题的课。以后在「我的 › 科目」里随时增删、改名、排序。", Type.aside, color = c.secondary)
                Spacer(Modifier.height(Space.s14))
                Subjects.universityPresets.forEach { name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Plate(name, null, Modifier.size(Size.rowPlateW, Size.rowPlateH), small = true, radius = Size.rRowPlate)
                        Spacer(Modifier.width(Space.s12))
                        Toggle(name, null, name in picked, Modifier.weight(1f)) { on -> if (on) picked.add(name) else picked.remove(name) }
                    }
                }
                LineField("其他课程（可选）", extra, { extra = it }, placeholder = "复变函数，数据结构（逗号分隔）", singleLine = true)
                Spacer(Modifier.height(Space.s14))
            }
            Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s12)) {
                if (!canGo) HText("勾上至少一门，或者先跳过", Type.aside, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = Space.s7))
                PrimaryButton("开始使用", enabled = canGo) {
                    repo.completeSubjectSetup(Subjects.universityPresets.filter { it in picked } + extras)
                }
                TextLink("先跳过，以后再加", Modifier.align(Alignment.CenterHorizontally)) { repo.completeSubjectSetup(emptyList()) }
            }
        }
    }
}

/** 小签：「AI 建议：线性代数」「新建科目 X」。 */
@Composable
fun SuggestChip(text: String, modifier: Modifier = Modifier, active: Boolean = true, onClick: () -> Unit = {}) {
    val c = LocalHatch.current
    Box(
        modifier.defaultMinSize(minHeight = Size.touch),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.clip(Radius.full).background(if (active) c.butter else c.sheet)
                .border(Size.hairline, if (active) c.ink else c.hairline, Radius.full)
                .then(if (active) Modifier.press(onClick = onClick) else Modifier)
                .padding(horizontal = Space.s12, vertical = Space.xs),
        ) { HText(text, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = if (active) LightHatch.ink else c.secondary, maxLines = 1) }
    }
}
