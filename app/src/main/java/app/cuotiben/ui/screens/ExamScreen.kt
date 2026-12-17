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
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import java.util.Calendar

@Composable
fun ExamScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val ctx = LocalContext.current
    val all by repo.questions.collectAsState(initial = emptyList())
    val logs by repo.logs.collectAsState(initial = emptyList())
    var name by remember { mutableStateOf(p.examName) }
    var date by remember { mutableLongStateOf(if (p.examDate > 0) p.examDate else 0L) }
    val subs = remember { mutableStateListOf<String>().apply { addAll(p.examSubjects) } }
    val subjects = remember(all) { all.map { it.subject }.distinct() }
    val today = Analysis.startOfDay(System.currentTimeMillis())
    val pool = all.count { subs.isEmpty() || it.subject in subs }
    val days = if (date > 0) ((date - today) / app.cuotiben.fsrs.Fsrs.DAY).toInt() else 0
    val valid = date > today && pool > 0

    Column(Modifier.fillMaxSize()) {
        DetailHeader("考前模式", { nav.pop() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).imePadding()) {
            HText(if (p.examEnabled) "冲刺进行中" else "在考试前，把每道错题过一遍", Type.detailTitle, maxLines = 2)
            HText("每天的目标 = 到期的题 + 按剩余天数平分的、考前还没复习过的题，弱点分高的先来。", Type.aside, color = c.secondary)
            LineField("考试名称", name, { name = it }, placeholder = "期末考试", singleLine = true)
            SettingRow("考试日期", if (date > 0) "${shortDate(date)} · 还有 $days 天" else "点这里选日期") {
                val cal = Calendar.getInstance().apply { if (date > 0) timeInMillis = date else add(Calendar.DAY_OF_YEAR, 14) }
                DatePickerDialog(ctx, { _, y, m, d ->
                    date = Calendar.getInstance().apply { clear(); set(y, m, d) }.timeInMillis
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).apply { datePicker.minDate = today + app.cuotiben.fsrs.Fsrs.DAY }.show()
            }
            Hairline()
            SectionHead("考哪些学科", if (subs.isEmpty()) "全部" else "${subs.size} 科")
            if (subjects.isEmpty()) HText("还没有错题。", Type.aside, color = c.secondary)
            subjects.forEach { s ->
                Toggle(s, "${all.count { it.subject == s }} 题", s in subs) { if (it) subs.add(s) else subs.remove(s) }
            }
            if (valid) {
                Spacer(Modifier.height(Space.s20))
                FigureStrip(listOf("$pool" to "考试范围", "$days" to "剩余天数", "${(pool + days - 1) / days.coerceAtLeast(1)}" to "每天新过"))
            }
            Spacer(Modifier.height(Space.s20))
        }
        Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!valid && date > 0 && date <= today) HText("考试日期要在今天之后", Type.aside, color = c.error)
            PrimaryButton(if (p.examEnabled) "保存" else "开始考前模式", enabled = valid) {
                if (!p.examEnabled) p.examStart = System.currentTimeMillis()
                p.examName = name.trim(); p.examDate = date; p.examSubjects = subs.toList(); p.examEnabled = true
                nav.say("考前模式已开始，今天的目标在「复习」里"); nav.pop()
            }
            if (p.examEnabled) TextLink("结束考前模式", color = c.error) { p.examEnabled = false; nav.say("已结束考前模式"); nav.pop() }
        }
    }
}
