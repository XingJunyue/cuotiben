package app.cuotiben.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.cuotiben.data.Repo
import app.cuotiben.export.PdfExporter
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ExportScreen(preset: List<String>?) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by repo.questions.collectAsState(initial = null)
    val picked = remember { mutableStateListOf<String>() }
    var answers by remember { mutableStateOf(true) }
    var onlyDue by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val list = all
    val subjects = remember(list) { list?.map { it.subject }?.distinct() ?: emptyList() }
    LaunchedEffect(subjects) { if (preset == null && picked.isEmpty()) picked.addAll(subjects) }
    val chosen = remember(list, picked.toList(), onlyDue) {
        val now = System.currentTimeMillis()
        (list ?: emptyList()).filter { q -> if (preset != null) q.id in preset else q.subject in picked }
            .filter { q -> !onlyDue || q.due <= now + app.cuotiben.fsrs.Fsrs.DAY }
            .sortedWith(compareBy({ it.subject }, { it.serial }))
    }
    val title = when {
        preset != null -> if (chosen.size == 1) "${chosen[0].subject} · No. ${chosen[0].serial}" else "选中的 ${chosen.size} 题"
        picked.size == 1 -> "${picked[0]}错题"
        else -> "错题汇编"
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; error = null
        scope.launch {
            val r = runCatching {
                // 每题所有图片（本地没有的从云端取回）
                val pics = chosen.filter { it.imageList.isNotEmpty() }.associate { it.id to repo.imageBytes(it) }
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openOutputStream(uri)!!.use { PdfExporter.write(it, chosen, answers, repo.images, title, imagesOf = { q -> pics[q.id] ?: emptyList() }) }
                }
            }
            busy = false
            r.onSuccess { nav.say("已导出 ${chosen.size} 题"); nav.pop() }.onFailure { error = "导出失败：" + (it.message ?: it.javaClass.simpleName) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        DetailHeader("导出 PDF", { nav.pop() })
        if (list == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingDots() } } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin)) {
                HText(title, Type.detailTitle, maxLines = 2)
                HText("A4 白底，适合打印；不附答案时每题留出作答区。", Type.aside, color = c.secondary)
                if (preset == null) {
                    SectionHead("学科", "${picked.size} / ${subjects.size}")
                    if (subjects.isEmpty()) HText("还没有错题可以导出。", Type.aside, color = c.secondary)
                    subjects.forEach { s ->
                        val n = list.count { it.subject == s }
                        Toggle(s, "$n 题", s in picked) { if (it) picked.add(s) else picked.remove(s) }
                    }
                }
                SectionHead("选项")
                Toggle("附上答案与笔记", "关掉就是一份可以重做的练习卷", answers) { answers = it }
                if (preset == null) Toggle("只导出近期到期的", "今天和明天要复习的题", onlyDue) { onlyDue = it }
                error?.let { Spacer(Modifier.height(Space.s12)); ErrorLine(it) }
                Spacer(Modifier.height(Space.s20))
            }
            Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12)) {
                PrimaryButton(if (chosen.isEmpty()) "没有可导出的题" else "导出 ${chosen.size} 题", enabled = chosen.isNotEmpty(), loading = busy) {
                    launcher.launch("错题本-${title}-${Repo.day(System.currentTimeMillis())}.pdf")
                }
            }
        }
    }
}
