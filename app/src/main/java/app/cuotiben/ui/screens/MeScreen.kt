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
    val scope = rememberCoroutineScope()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    var pendingBytes by remember { mutableLongStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) { withContext(Dispatchers.IO) { cacheBytes = repo.images.cacheBytes(); pendingBytes = repo.images.pendingBytes() } }
    val dirty by repo.dirtyCount.collectAsState(initial = 0)
    val nbPending by repo.notebookPendingCount.collectAsState(initial = 0)
    var backupImages by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf<String?>(null) }
    var showLicense by remember { mutableStateOf(false) }
    var keyDraft by remember { mutableStateOf("") }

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

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(todayCaps(), "我的")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.margin).imePadding()) {
            // —— 账户与同步 ——
            SectionHead("云端同步", if (p.signedIn) "Google Drive" else "未登录")
            if (p.signedIn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        HText(p.account, Type.rowTitle, maxLines = 1)
                        HText(
                            when {
                                p.syncing -> "正在同步…"
                                p.lastSync == 0L -> "还没同步过"
                                else -> "上次同步 " + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(p.lastSync)) + if (dirty > 0) " · $dirty 题待上传" else " · 已是最新"
                            },
                            Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary,
                        )
                        HText("改动随时同步，另外每小时自动同步一次", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
                    }
                    if (p.syncing) LoadingDots() else RoundKey(Glyph.Sync, "立即同步", label = "立即同步") { repo.requestSync(); nav.say("开始同步") }
                }
                if (p.syncError.isNotEmpty()) { Spacer(Modifier.height(Space.s10)); ErrorLine(p.syncError) { repo.requestSync() } }
                TextLink("退出登录", Modifier.align(Alignment.Start)) { nav.signOut() }
            } else {
                HText("错题以 Google Drive 的应用专属空间为准（你的网盘里看不到、也不占文件列表），手机上只留缓存。", Type.aside, color = c.secondary)
                LineField("Google 账号", p.account, { p.account = it.trim() }, singleLine = true, keyboard = KeyboardType.Email)
                HText("默认 ${app.cuotiben.data.Prefs.DEFAULT_ACCOUNT}；清空此栏，登录时可在手机上的账号里任选。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
                if (p.syncError.isNotEmpty()) { ErrorLine(p.syncError); Spacer(Modifier.height(Space.s10)) }
                PrimaryButton("登录 Google 账号") { nav.signIn() }
            }

            // —— 科目 ——
            SectionHead("科目", "${repo.subjects.size} 门")
            SettingRow("科目管理", repo.subjects.take(4).joinToString("、") { it.name }.ifEmpty { "添加、改名、排序、删除" } + if (repo.subjects.size > 4) "…" else "") { nav.push(Route.Subjects) }

            // —— 缓存 ——
            SectionHead("本地缓存", "上限 50 MB")
            FigureStrip(listOf(fmtSize(cacheBytes) to "缩略图缓存", fmtSize(pendingBytes) to "待上传原图", "$dirty" to "待同步题"))
            TextLink("清除缓存", Modifier.align(Alignment.Start)) {
                repo.images.clearCache(); refresh++; nav.say("缓存已清空，图片会按需从云端取回")
            }

            // —— 提醒 ——
            SectionHead("复习提醒")
            Toggle("每天提醒", "有到期的错题时发一条通知", p.reminderEnabled) { p.reminderEnabled = it; Reminder.schedule(ctx) }
            if (p.reminderEnabled) {
                val m = p.reminderMinuteOfDay.toInt()
                SettingRow("提醒时间", "%02d:%02d".format(m / 60, m % 60)) {
                    TimePickerDialog(ctx, { _, h, min -> p.reminderMinuteOfDay = (h * 60 + min).toLong(); Reminder.schedule(ctx) }, m / 60, m % 60, true).show()
                }
            }

            // —— 考前模式 ——
            val upcoming = app.cuotiben.data.Analysis.upcomingExams(repo.exams, System.currentTimeMillis())
            SectionHead("考前模式", if (upcoming.isEmpty()) null else "${upcoming.size} 场")
            val next = upcoming.firstOrNull()
            SettingRow(next?.name?.ifBlank { "考试" } ?: "添加考试", if (next != null) "最近一场还有 " + daysUntil(next.date) + " 天" else "按考试日期排每日复习，可以加好几场") { nav.push(Route.Exam) }

            // —— 已掌握 ——
            SectionHead("已掌握", if (p.archiveAfter == 0) "不自动归档" else "连续答对 ${p.archiveAfter} 次归档")
            HText("归档的题不出现在列表和复习里，可在筛选里找回。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
            val opts = listOf(0 to "不自动", 2 to "2 次", 3 to "3 次", 4 to "4 次", 5 to "5 次")
            ChipRow(opts.map { it.second }, setOf(opts.firstOrNull { it.first == p.archiveAfter }?.second ?: "${p.archiveAfter} 次")) { l -> p.archiveAfter = opts.first { it.second == l }.first }

            // —— 导出与备份 ——
            SectionHead("导出与备份")
            SettingRow("导出 PDF", "按学科挑题，可选附答案，方便打印") { nav.push(Route.Export(null)) }
            Hairline()
            SettingRow("备份为 JSON", "全部错题与复习记录") { backupLauncher.launch("错题本备份-${Repo.day(System.currentTimeMillis())}.json") }
            Toggle("备份含图片", "文件会大一些", backupImages) { backupImages = it }
            Hairline()
            SettingRow("从 JSON 导入", "按最后修改时间合并，不会覆盖更新的本地记录") { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
            busy?.let { Row(Modifier.padding(vertical = Space.s10), verticalAlignment = Alignment.CenterVertically) { LoadingDots(); Spacer(Modifier.width(Space.s10)); HText(it, Type.aside, color = c.secondary) } }

            // —— 笔记本 ——
            SectionHead("笔记本", if (p.notebookEnabled) (if (nbPending > 0) "$nbPending 题待上传" else "已同步") else "未开启")
            Toggle("保存时上传到笔记本", "每个学科一本；每天合并成一份 PDF 上传，问助手时立即上传", p.notebookEnabled) {
                p.notebookEnabled = it
                if (it && !p.notebookAuthorized) nav.authorizeNotebook()
                if (it) repo.requestSync()
            }
            if (p.notebookEnabled) {
                LineField("GCP 项目 ID", p.gcpProject, { p.gcpProject = it }, placeholder = "用于 x-goog-user-project 请求头，默认 ${app.cuotiben.data.Prefs.DEFAULT_GCP_PROJECT}", singleLine = true)
                LineField("笔记本网页地址", p.notebookUrlTemplate, { p.notebookUrlTemplate = it }, singleLine = true, style = Type.rowTitle)
                if (!p.notebookAuthorized) TextLink("授权笔记本", Modifier.align(Alignment.Start)) { nav.authorizeNotebook() }
                if (p.notebookError.isNotEmpty()) ErrorLine(p.notebookError) { if (!p.notebookAuthorized) nav.authorizeNotebook() else repo.requestSync() }
            }

            // —— 自定义讲解 ——
            SectionHead("自定义讲解", if (p.aiConfigured) "已配置" else "未配置")
            HText("填写任意 OpenAI 兼容接口后，题目里的「对话」能一步步讲题、随时追问，还能自动归类科目、识别知识点。", Type.aside, color = c.secondary)
            LineField("接口地址", p.aiBaseUrl, { p.aiBaseUrl = it }, placeholder = "https://api.example.com/v1", singleLine = true, keyboard = KeyboardType.Uri, style = Type.rowTitle)
            LineField("API Key", keyDraft, { keyDraft = it; p.setAiKey(it) }, placeholder = if (p.aiKeySet) "已加密保存（输入可替换）" else "sk-…", singleLine = true, password = true, style = Type.rowTitle)
            LineField("模型", p.aiModel, { p.aiModel = it }, placeholder = "例如 gpt-4o-mini", singleLine = true, style = Type.rowTitle)
            if (p.aiConfigured) {
                Toggle("对话时附上题图", "模型需支持看图；不支持时自动只发文字", p.aiVision) { p.aiVision = it }
                Toggle("新题保存后自动归类科目", "没手动挑科目时，AI 归到最合适的一门（最多等 8 秒，不影响保存）", p.aiAutoSubject) { p.aiAutoSubject = it }
                Toggle("保存时自动识别知识点", "知识点留空时才会识别", p.aiAutoTag) { p.aiAutoTag = it }
                if (p.aiKeySet) TextLink("清除密钥", Modifier.align(Alignment.Start), color = c.error) { p.setAiKey(""); keyDraft = "" }
            }

            // —— 外观与关于 ——
            SectionHead("外观")
            Toggle("深色跟随系统", "默认始终浅色", p.darkFollowSystem) { p.darkFollowSystem = it }
            SectionHead("关于", "版本 ${BuildConfig.VERSION_NAME}")
            SettingRow("开源许可", "FSRS、KaTeX、marked 等") { showLicense = true }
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
