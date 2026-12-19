package app.cuotiben.ui.screens

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.cuotiben.data.Analysis
import app.cuotiben.data.Exam
import app.cuotiben.fsrs.Fsrs
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import java.util.Calendar
import java.util.UUID

/** 考前模式：考试列表 + 添加。每场只算自己选的科目；每日配额按各场合并，越近的考试越先排；过期的考试自动收起。 */
@Composable
fun ExamScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val all by repo.activeQuestions.collectAsState(initial = emptyList())
    val logs by repo.logs.collectAsState(initial = emptyList())
    val now = System.currentTimeMillis()
    val exams = remember(repo.prefs.examsJson) { repo.exams.sortedBy { it.date } }
    val upcoming = exams.filter { Analysis.daysLeft(it, now) >= 0 }
    val past = exams.filter { Analysis.daysLeft(it, now) < 0 }.reversed()
    val plan = remember(all, logs, repo.prefs.examsJson) { Analysis.examPlan(exams, all, logs, now) }
    var editing by remember { mutableStateOf<Exam?>(null) }
    var showPast by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        DetailHeader("考前冲刺", { nav.pop() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
            HText(if (upcoming.isEmpty()) "在考试前，把每道错题过一遍" else "冲刺进行中", Type.detailTitle, maxLines = 2)
            HText("加上考试日期和范围，每天自动排好今天要过的题；考前范围内的错题至少过一遍，几场一起时越近的越先排。", Type.aside, color = c.secondary)
            if (plan != null) {
                Spacer(Modifier.height(Space.s20))
                FigureStrip(listOf("${plan.target}" to "今日目标", "${plan.pool}" to "考试范围", (if (plan.daysLeft == 0) "今天" else "${plan.daysLeft} 天") to "最近一场"))
            }
            SectionHead("考试", if (upcoming.isEmpty()) null else "${upcoming.size} 场")
            if (upcoming.isEmpty()) HText("还没有要考的试。", Type.aside, color = c.secondary)
            upcoming.forEach { e -> ExamRow(e, Analysis.examPool(e, all).size, now) { editing = e } }
            if (past.isNotEmpty()) {
                Spacer(Modifier.height(Space.s10))
                TextLink(if (showPast) "收起已结束的考试" else "已结束 ${past.size} 场", Modifier.align(Alignment.Start), color = c.secondary) { showPast = !showPast }
                if (showPast) past.forEach { e -> ExamRow(e, null, now) { editing = e } }
            }
            Spacer(Modifier.height(Space.s20))
        }
        Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12)) {
            // 默认带上当前科目（上次记题用的那门），用户可以改
            PrimaryButton("添加考试") { editing = Exam("", "", 0L, listOfNotNull(repo.defaultSubject()?.name), 0L) }
        }
    }
    val e = editing
    ExamSheet(e, { editing = null })
    }
}

@Composable
private fun ExamRow(e: Exam, pool: Int?, now: Long, onClick: () -> Unit) {
    val c = LocalHatch.current
    val days = Analysis.daysLeft(e, now)
    val dayText = when { days < 0 -> "已结束"; days == 0 -> "今天"; else -> "还有 $days 天" }
    SettingRow(
        e.name.ifBlank { "考试" },
        "${shortDate(e.date)} · $dayText · " + (if (e.subjects.isEmpty()) "还没选科目" else e.subjects.joinToString("、")) + (pool?.let { " · $it 题" } ?: ""),
        onClick,
    )
    Hairline()
}

/** 添加/编辑一场考试（从底部拉起）。 */
@Composable
private fun ExamSheet(e: Exam?, onDismiss: () -> Unit) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val ctx = LocalContext.current
    val all by repo.questions.collectAsState(initial = emptyList())
    val isNew = e?.id.isNullOrEmpty()
    var name by remember(e) { mutableStateOf(e?.name ?: "") }
    var date by remember(e) { mutableLongStateOf(e?.date ?: 0L) }
    val subs = remember(e) { mutableStateListOf<String>().apply { addAll(e?.subjects ?: emptyList()) } }
    val subjects = (repo.subjects.map { it.name } + all.map { it.subject }).distinct()
    val today = Analysis.startOfDay(System.currentTimeMillis())
    val valid = date > 0 && (date >= today || !isNew) && subs.isNotEmpty()
    BottomSheet(e != null, onDismiss, if (isNew) "添加考试" else "编辑考试") {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
            LineField("考试名称", name, { name = it }, placeholder = "高数期末", singleLine = true)
            SettingRow("考试日期", if (date > 0) shortDate(date) + " · " + (((Analysis.startOfDay(date) - today) / Fsrs.DAY).let { if (it < 0) "已结束" else if (it == 0L) "今天" else "还有 $it 天" }) else "点这里选日期") {
                val cal = Calendar.getInstance().apply { if (date > 0) timeInMillis = date else add(Calendar.DAY_OF_YEAR, 14) }
                DatePickerDialog(ctx, { _, y, m, d -> date = Calendar.getInstance().apply { clear(); set(y, m, d) }.timeInMillis },
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply { datePicker.minDate = today }.show()
            }
            Hairline()
            SectionHead("考哪些学科", if (subs.isEmpty()) "至少选一科" else "${subs.size} 科")
            HText("这场考试只算选中科目的错题。", Type.aside, color = c.secondary)
            subjects.forEach { s -> Toggle(s, "${all.count { it.subject == s && !it.archived }} 题", s in subs) { if (it) subs.add(s) else subs.remove(s) } }
            Spacer(Modifier.height(Space.s14))
        }
        Column(Modifier.padding(horizontal = Space.margin).padding(bottom = Space.s12)) {
            PrimaryButton(if (subs.isEmpty() && date > 0) "先选考哪几科" else "保存", enabled = valid) {
                val base = if (isNew) Exam(UUID.randomUUID().toString(), "", 0L, emptyList(), System.currentTimeMillis()) else e!!
                repo.saveExam(base.copy(name = name.trim(), date = date, subjects = subs.toList()))
                nav.say(if (isNew) "已添加，今天的目标在「复习」里" else "已保存")
                onDismiss()
            }
            if (!isNew) TextLink("删除这场考试", Modifier.align(Alignment.CenterHorizontally), color = c.error) {
                val gone = e!!
                repo.deleteExam(gone.id); onDismiss()
                nav.sayUndo("已删除「${gone.name.ifBlank { "考试" }}」") { repo.saveExam(gone) }
            }
        }
    }
}
