package app.cuotiben.ui.screens

import android.app.TimePickerDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import app.cuotiben.BuildConfig
import app.cuotiben.Reminder
import app.cuotiben.data.Repo
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun MeScreen() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val ctx = LocalContext.current
    val dirty by repo.dirtyCount.collectAsState(initial = 0)
    val nbPending by repo.notebookPendingCount.collectAsState(initial = 0)
    var showLicense by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(todayCaps(), "我的")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).imePadding()) {
            // —— 同步：最重要的状态放最上面（选后端、登录等都在「同步」页里）——
            SectionHead("同步", if (p.syncReady) app.cuotiben.data.Backends.label(p.syncBackend) else "没开启")
            if (p.syncReady) {
                Row(Modifier.fillMaxWidth().press { nav.push(Route.Settings("sync")) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        HText(p.syncAccount.ifEmpty { app.cuotiben.data.Backends.label(p.syncBackend) }, Type.rowTitle, maxLines = 1)
                        HText(syncStatusText(p, dirty), Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
                    }
                    if (p.syncing) LoadingDots() else RoundKey(Glyph.Sync, "立即同步", label = "立即同步") { repo.requestSync(); nav.say("开始同步") }
                }
                if (p.syncError.isNotEmpty()) { Spacer(Modifier.height(Space.s10)); ErrorLine(p.syncError) { nav.push(Route.Settings("sync")) } }
                TextLink("同步设置", Modifier.align(Alignment.Start)) { nav.push(Route.Settings("sync")) }
            } else {
                HText("开了同步，换手机、重装都不丢题。可以用 Google Drive、坚果云等。", Type.aside, color = c.secondary)
                if (p.syncError.isNotEmpty()) { Spacer(Modifier.height(Space.s10)); SyncErrorLine(p.syncError) }
                Spacer(Modifier.height(Space.s14))
                PrimaryButton("开启同步") { nav.push(Route.Settings("sync")) }
            }

            // —— 学习 ——
            SectionHead("学习")
            SettingRow("科目", repo.subjects.take(4).joinToString("、") { it.name }.ifEmpty { "添加、改名、排序" } + if (repo.subjects.size > 4) " 等 ${repo.subjects.size} 门" else "") { nav.push(Route.Subjects) }
            Hairline()
            Toggle("每天提醒我复习", if (p.reminderEnabled) "有要复习的题时发一条通知" else "关着", p.reminderEnabled) { p.reminderEnabled = it; Reminder.schedule(ctx) }
            if (p.reminderEnabled) {
                val m = p.reminderMinuteOfDay.toInt()
                SettingRow("提醒时间", "%02d:%02d".format(m / 60, m % 60)) {
                    TimePickerDialog(ctx, { _, h, min -> p.reminderMinuteOfDay = (h * 60 + min).toLong(); Reminder.schedule(ctx) }, m / 60, m % 60, true).show()
                }
            }
            Hairline()
            val upcoming = app.cuotiben.data.Analysis.upcomingExams(repo.exams, System.currentTimeMillis())
            val next = upcoming.firstOrNull()
            SettingRow("考前冲刺", if (next != null) "${next.name.ifBlank { "考试" }}还有 ${daysUntil(next.date)} 天" + (if (upcoming.size > 1) " · 共 ${upcoming.size} 场" else "") else "加上考试日期，每天排好要过的题") { nav.push(Route.Exam) }
            Hairline()
            HText("答对几次就算掌握", Type.rowTitle, modifier = Modifier.padding(top = Space.s10))
            HText("连续答对这么多次，题会自动收起，不再出现在列表和复习里（筛选里能找回）。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
            val opts = listOf(0 to "不收起", 2 to "2 次", 3 to "3 次", 4 to "4 次", 5 to "5 次")
            ChipRow(opts.map { it.second }, setOf(opts.firstOrNull { it.first == p.archiveAfter }?.second ?: "${p.archiveAfter} 次")) { l -> p.archiveAfter = opts.first { it.second == l }.first }

            // —— 讲题与笔记本（二级页）——
            SectionHead("讲题")
            SettingRow("讲题助手", if (p.aiConfigured) "已接好 · ${p.aiModel}" else "没设置 · 接上后题目里能一步步讲题、追问") { nav.push(Route.Settings("ai")) }
            Hairline()
            SettingRow("笔记本", when {
                !p.notebookEnabled -> "没开启 · 每个学科一本，可以在网页里问"
                p.notebookError.isNotEmpty() -> "出了点问题：" + p.notebookError.take(24)
                nbPending > 0 -> "$nbPending 道题等着上传（每天晚上一次）"
                else -> "已开启 · 都已上传"
            }) { nav.push(Route.Settings("notebook")) }

            // —— 数据 ——
            SectionHead("数据")
            SettingRow("导出 PDF", "按学科挑题，可附答案，方便打印") { nav.push(Route.Export(null)) }
            Hairline()
            SettingRow("缓存与 JSON 备份", "导出 / 导入 JSON，清理图片缓存") { nav.push(Route.Settings("data")) }

            // —— 外观与关于 ——
            SectionHead("其他")
            Toggle("深色跟随系统", "默认始终浅色", p.darkFollowSystem) { p.darkFollowSystem = it }
            SettingRow("开源许可", "FSRS、KaTeX、marked 等") { showLicense = true }
            HText("版本 ${BuildConfig.VERSION_NAME}" + if (BuildConfig.PREVIEW) " · 预览版" else "", Type.caps, color = c.secondary, modifier = Modifier.padding(top = Space.s14))
            Spacer(Modifier.height(Space.s26))
        }
    }

    if (showLicense) AlertDialog(
        onDismissRequest = { showLicense = false }, containerColor = c.sticker,
        title = { HText("开源许可", Type.section) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                HText("FSRS（Free Spaced Repetition Scheduler）\n算法与默认参数来自 open-spaced-repetition，MIT 许可。\nCopyright (c) open-spaced-repetition contributors\n\n" +
                    "KaTeX 0.16（公式渲染）\nCopyright (c) 2013-2020 Khan Academy and other contributors，MIT 许可。\n\n" +
                    "marked 12（Markdown 渲染）\nCopyright (c) 2018+ MarkedJS；Copyright (c) 2011-2018 Christopher Jeffrey，MIT 许可。\n\n" +
                    "文字识别使用 Google ML Kit（按其服务条款随应用分发）。\n\n" + MIT_TEXT, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
            }
        },
        confirmButton = { TextLink("好") { showLicense = false } },
    )
}

/** 「我的」二级页：讲题助手 / 笔记本 / 同步 / 缓存与 JSON 备份。 */
@Composable
fun SettingsScreen(section: String) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val title = when {
        section == "ai" -> "讲题助手"
        section == "notebook" -> "笔记本"
        section == "sync" -> "同步"
        section.startsWith("sync-") -> "同步位置"
        else -> "缓存与 JSON 备份"
    }
    var picker by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            DetailHeader(title, { nav.pop() })
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).imePadding()) {
                when {
                    section == "ai" -> AiSettings(onPickModel = { picker = true })
                    section == "notebook" -> NotebookSettings()
                    section == "sync" -> SyncSettings()
                    section.startsWith("sync-") -> BackendSettings(section.removePrefix("sync-"))
                    else -> DataSettings()
                }
                Spacer(Modifier.height(Space.s26))
            }
        }
        if (section == "ai") ModelPickerSheet(picker, { picker = false })
    }
}

@Composable
private fun ColumnScope.NotebookSettings() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val nbPending by repo.notebookPendingCount.collectAsState(initial = 0)
    var advanced by remember { mutableStateOf(false) }
    HText("每个学科一本笔记本", Type.detailTitle, maxLines = 2)
    HText("保存的错题每天晚上（约 21:30，有网时）合成一份 PDF 传进对应学科的笔记本；在题目里点「去笔记本里问」会立刻上传这道题并打开网页。已经传过、没改过的题不会重复上传。", Type.aside, color = c.secondary)
    SectionHead("状态", if (p.notebookEnabled) (if (nbPending > 0) "$nbPending 题等着上传" else "都已上传") else "没开启")
    Toggle("保存的题传到笔记本", "需要先登录 Google 账号", p.notebookEnabled) {
        p.notebookEnabled = it
        if (it && !p.notebookAuthorized) nav.authorizeNotebook()
        if (it) repo.requestSync()
    }
    if (p.notebookEnabled && !p.notebookAuthorized) { Spacer(Modifier.height(Space.s10)); PrimaryButton("授权笔记本") { nav.authorizeNotebook() } }
    if (p.notebookError.isNotEmpty()) { Spacer(Modifier.height(Space.s10)); ErrorLine(p.notebookError) { if (!p.notebookAuthorized) nav.authorizeNotebook() else repo.requestSync() } }
    if (p.notebookEnabled) {
        SettingRow("高级设置", if (advanced) "收起" else "Google Cloud 项目、网页地址（一般不用改）") { advanced = !advanced }
        if (advanced) {
            LineField("GCP 项目 ID", p.gcpProject, { p.gcpProject = it }, placeholder = "用于 x-goog-user-project 请求头，默认 ${app.cuotiben.data.Prefs.DEFAULT_GCP_PROJECT}", singleLine = true)
            LineField("笔记本网页地址", p.notebookUrlTemplate, { p.notebookUrlTemplate = it }, singleLine = true, style = Type.rowTitle)
        }
    }
}

@Composable
private fun ColumnScope.DataSettings() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var pendingBytes by remember { mutableLongStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { withContext(Dispatchers.IO) { cacheBytes = repo.images.cacheBytes(); pendingBytes = repo.images.pendingBytes() } }
    val dirty by repo.dirtyCount.collectAsState(initial = 0)
    var backupImages by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf<String?>(null) }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = "正在备份…"
        scope.launch {
            val r = runCatching { val b = repo.backupJson(backupImages); withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(b) } }; b.size }
            busy = null
            nav.say(r.fold({ "已备份 ${fmtSize(it.toLong())}" }, { "备份失败：${it.message ?: ""}" }))
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = "正在导入…"
        scope.launch {
            val r = runCatching { val b = withContext(Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }; repo.importJson(b) }
            busy = null; refresh++
            nav.say(r.fold({ (n, s) -> "导入 $n 题" + if (s > 0) "，$s 题本地更新，已跳过" else "" }, { "导入失败：${it.message ?: "文件格式不对"}" }))
        }
    }
    SectionHead("备份到文件")
    SettingRow("备份为 JSON", "全部错题与复习记录，存到你选的位置") { backupLauncher.launch("错题本备份-${Repo.day(System.currentTimeMillis())}.json") }
    Toggle("备份里带上图片", "文件会大一些", backupImages) { backupImages = it }
    Hairline()
    SettingRow("从 JSON 恢复", "按最后修改时间合并，不会覆盖更新的本地记录") { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
    busy?.let { Row(Modifier.padding(vertical = Space.s10), verticalAlignment = Alignment.CenterVertically) { LoadingDots(); Spacer(Modifier.width(Space.s10)); HText(it, Type.aside, color = c.secondary) } }
    SectionHead("本机缓存", "上限 50 MB")
    FigureStrip(listOf(fmtSize(cacheBytes) to "缩略图", fmtSize(pendingBytes) to "等着上传的原图", "$dirty" to "等着同步的题"))
    TextLink("清除缩略图缓存", Modifier.align(Alignment.Start)) {
        repo.images.clearCache(); refresh++; nav.say("缓存已清空，图片会按需从云端取回")
    }
}

@Composable
fun SettingRow(title: String, aside: String?, onClick: () -> Unit) {
    val c = LocalHatch.current
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch).press(onClick = onClick).padding(vertical = Space.s10), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            HText(title, Type.rowTitle)
            if (aside != null) HText(aside, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
        }
        GlyphIcon(Glyph.Chevron, tint = c.secondary)
    }
}

fun fmtSize(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "${b / 1024} KB"
    else -> "%.1f MB".format(b / 1048576.0)
}

fun daysUntil(t: Long): Long = ((t - app.cuotiben.data.Analysis.startOfDay(System.currentTimeMillis())) / app.cuotiben.fsrs.Fsrs.DAY).coerceAtLeast(0)

const val MIT_TEXT = "Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the \"Software\"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:\n\nThe above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.\n\nTHE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE."
