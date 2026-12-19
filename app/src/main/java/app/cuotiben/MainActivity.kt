package app.cuotiben

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import app.cuotiben.sync.GoogleAuth
import app.cuotiben.ui.*
import app.cuotiben.ui.components.Glyph
import app.cuotiben.ui.components.TabBar
import app.cuotiben.ui.screens.*
import app.cuotiben.ui.theme.*
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    companion object { const val EXTRA_OPEN = "open"; const val EXTRA_TAB = "tab"; const val EXTRA_SHARED_IMAGES = "sharedImages" }
    internal val nav = Nav()
    private val repo get() = (application as CuotiApp).repo
    /** 助手要恢复备份时等着的文件选择（选完放字节，取消放 null）。 */
    private var pendingBackupPick: kotlinx.coroutines.CompletableDeferred<ByteArray?>? = null

    /** 助手要求的跳转 → 具体页面。 */
    private fun onAgentNav(to: app.cuotiben.assist.AgentNav) {
        when (to) {
            is app.cuotiben.assist.AgentNav.Question -> {
                // 随手问刚存成错题：助手首页别再停在那串（已经挪进题目了）
                val t = nav.thread
                if (to.chat && t != null && repo.freeChat(t) == null) nav.thread = null
                nav.push(Route.Detail(to.id, chat = to.chat))
            }
            is app.cuotiben.assist.AgentNav.Book -> { nav.stack.clear(); nav.tab = Tabs.QUESTIONS; nav.book = to.key }
            is app.cuotiben.assist.AgentNav.Page -> when (to.page) {
                "me" -> { nav.stack.clear(); nav.tab = Tabs.ME }
                "review" -> { nav.stack.clear(); nav.tab = Tabs.REVIEW }
                "stats" -> { nav.stack.clear(); nav.tab = Tabs.STATS }
                "notebook" -> nav.push(Route.Settings("notebook"))
                "backup" -> nav.push(Route.Settings("data"))
                "sync" -> nav.push(Route.Settings("sync"))
                "subjects" -> nav.push(Route.Subjects)
                "exams" -> nav.push(Route.Exam)
            }
            is app.cuotiben.assist.AgentNav.Review -> nav.push(Route.Review(ReviewMode.Ids(to.ids, to.title)))
            is app.cuotiben.assist.AgentNav.Export -> nav.push(Route.Export(to.ids))
            is app.cuotiben.assist.AgentNav.FreeChat -> { nav.stack.clear(); nav.tab = Tabs.ASSISTANT; nav.assistDraft = null; nav.thread = to.id }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching { CrashGuard.install(this) }
        runCatching { enableEdgeToEdge() }
        runCatching { handleIntent(intent) }
        val crash = CrashGuard.pending(this)
        if (crash != null) showCrash(crash) else showApp()
    }

    /** 「上次崩溃了」：纯原生 View，不依赖 Compose / 主题 / 数据库，保证一定能显示。 */
    private fun showCrash(trace: String) {
        val dp = resources.displayMetrics.density
        val pad = (20 * dp).toInt()
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(0xFFF0EAD8.toInt())
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(android.widget.TextView(this).apply {
            text = "上次崩溃了"; textSize = 22f; setTextColor(0xFF222322.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(android.widget.TextView(this).apply {
            text = "下面是出错信息。点「复制」发给开发者，再点「继续」照常进入应用。"
            textSize = 14f; setTextColor(0xFF696457.toInt()); setPadding(0, pad / 2, 0, pad / 2)
        })
        val scroll = android.widget.ScrollView(this)
        scroll.addView(android.widget.TextView(this).apply {
            text = trace; textSize = 11f; setTextColor(0xFF222322.toInt()); setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        })
        root.addView(scroll, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, pad / 2, 0, 0) }
        row.addView(android.widget.Button(this).apply {
            text = "复制"
            setOnClickListener {
                runCatching {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("错题本崩溃信息", trace))
                    android.widget.Toast.makeText(this@MainActivity, "已复制", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(android.widget.Button(this).apply {
            text = "继续"
            setOnClickListener { CrashGuard.clear(this@MainActivity); showApp() }
        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)
        root.fitsSystemWindows = true
        setContentView(root)
    }

    private fun showApp() {
        runCatching { if (repo.prefs.syncReady) repo.requestSync() }
        setContent {
            val dark = repo.prefs.darkFollowSystem && isSystemInDarkTheme()
            HatchTheme(dark) {
                val view = LocalView.current
                SideEffect {
                    val ctl = WindowCompat.getInsetsController(window, view)
                    ctl.isAppearanceLightStatusBars = !dark; ctl.isAppearanceLightNavigationBars = !dark
                }
                CompositionLocalProvider(LocalRepo provides repo, LocalNav provides nav) { Root() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        i?.getStringExtra(EXTRA_OPEN)?.let { nav.stack.clear(); nav.push(Route.Detail(it)) }
        if (i?.hasExtra(EXTRA_TAB) == true) { nav.stack.clear(); nav.tab = i.getIntExtra(EXTRA_TAB, 0) }
        // 分享进来的图片：进录题流程（裁剪 + 识字）
        i?.getStringArrayListExtra(EXTRA_SHARED_IMAGES)?.takeIf { it.isNotEmpty() }?.let { nav.stack.clear(); nav.tab = 0; nav.push(Route.Edit(null, it.toList())) }
    }

    private fun authError(e: Throwable): String = when ((e as? ApiException)?.statusCode) {
        10 -> "OAuth 客户端未配置：请在 Google Cloud 控制台为包名 app.cuotiben + 签名 SHA-1 创建 Android 客户端"
        7 -> "网络不可用"
        16, 12501 -> "已取消"
        else -> "授权失败：" + (e.message ?: e.javaClass.simpleName).take(80)
    }

    @Composable
    private fun Root() {
        val c = LocalHatch.current
        val driveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r: ActivityResult ->
            runCatching {
                val res = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data)
                repo.prefs.signedIn = res.accessToken != null
                GoogleAuth.emailOf(res)?.let { repo.prefs.account = it }
                if (repo.prefs.signedIn) { repo.prefs.syncError = ""; repo.onDriveSignedIn(); nav.say("已登录，正在同步"); repo.requestSync(); runCatching { app.cuotiben.data.Repo.scheduleHourlySync(this@MainActivity) } }
            }.onFailure { repo.pendingDriveSwitch = null; val m = authError(it); repo.prefs.syncError = m; nav.say(m) }
        }
        val nbLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r: ActivityResult ->
            runCatching {
                val res = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data)
                repo.prefs.notebookAuthorized = res.accessToken != null
                if (repo.prefs.notebookAuthorized) { repo.prefs.notebookError = ""; nav.say("笔记本已授权"); repo.requestSync() }
            }.onFailure { repo.prefs.notebookError = authError(it) }
        }
        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val d = pendingBackupPick; pendingBackupPick = null
            if (d != null) {
                if (uri == null) d.complete(null)
                else lifecycleScope.launch {
                    d.complete(runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { contentResolver.openInputStream(uri)!!.use { it.readBytes() } } }.getOrNull())
                }
            }
        }
        LaunchedEffect(Unit) {
            repo.backupPicks.collect { d ->
                pendingBackupPick?.complete(null)
                pendingBackupPick = d
                runCatching { backupPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                    .onFailure { pendingBackupPick = null; d.complete(null) }
            }
        }
        LaunchedEffect(Unit) { repo.agentNav.collect { runCatching { onAgentNav(it) } } }
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33 && repo.prefs.reminderEnabled) runCatching { notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        nav.signIn = {
            lifecycleScope.launch {
                nav.say("正在打开 Google 登录…")
                // 先丢掉可能已失效的缓存 token，避免「已登录」却一直同步失败
                runCatching { repo.driveToken()?.let { GoogleAuth.invalidate(this@MainActivity, it) } }
                runCatching { GoogleAuth.authorize(this@MainActivity, GoogleAuth.DRIVE, repo.prefs.account) }
                    .recoverCatching { if (repo.prefs.account.isBlank()) throw it else GoogleAuth.authorize(this@MainActivity, GoogleAuth.DRIVE, null) }
                    .onSuccess { res ->
                        if (res.hasResolution()) driveLauncher.launch(IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build())
                        else {
                            repo.prefs.signedIn = true; GoogleAuth.emailOf(res)?.let { repo.prefs.account = it }
                            repo.prefs.syncError = ""; repo.onDriveSignedIn(); nav.say("已登录，正在同步"); repo.requestSync(); runCatching { app.cuotiben.data.Repo.scheduleHourlySync(this@MainActivity) }
                        }
                    }
                    .onFailure { repo.pendingDriveSwitch = null; val m = authError(it); repo.prefs.syncError = m; nav.say(m) }
            }
        }
        nav.signOut = {
            lifecycleScope.launch {
                runCatching { repo.driveToken()?.let { GoogleAuth.invalidate(this@MainActivity, it) } }
                repo.prefs.signedIn = false; repo.prefs.notebookAuthorized = false; nav.say("已退出，本地错题仍保留")
                if (repo.prefs.syncBackend == app.cuotiben.data.Backends.GDRIVE) runCatching { app.cuotiben.data.Repo.cancelHourlySync(this@MainActivity) }
            }
        }
        nav.authorizeNotebook = {
            lifecycleScope.launch {
                runCatching { GoogleAuth.authorize(this@MainActivity, GoogleAuth.NOTEBOOK, repo.prefs.account) }
                    .onSuccess { res ->
                        if (res.hasResolution()) nbLauncher.launch(IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build())
                        else { repo.prefs.notebookAuthorized = true; repo.prefs.notebookError = ""; repo.requestSync() }
                    }
                    .onFailure { repo.prefs.notebookError = authError(it) }
            }
        }
        nav.openUrl = { url ->
            runCatching {
                CustomTabsIntent.Builder()
                    .setDefaultColorSchemeParams(CustomTabColorSchemeParams.Builder().setToolbarColor(c.paper.toArgb()).build())
                    .setShowTitle(true).build().launchUrl(this, Uri.parse(url))
            }.onFailure { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
        }
        nav.copy = { text ->
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("错题本", text))
        }

        LaunchedEffect(Unit) { repo.notices.collect { nav.say(it) } }

        BackHandler(enabled = nav.stack.isNotEmpty()) { nav.pop() }
        BackHandler(enabled = nav.stack.isEmpty() && nav.tab != 0) { nav.tab = 0 }

        val reduce = LocalReduceMotion.current
        Box(Modifier.fillMaxSize().background(c.paper)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (nav.tab) {
                        Tabs.QUESTIONS -> QuestionsScreen()
                        Tabs.ASSISTANT -> AssistantScreen()
                        Tabs.REVIEW -> ReviewTab()
                        Tabs.STATS -> StatsScreen()
                        else -> MeScreen()
                    }
                }
                TabBar(
                    listOf(Glyph.Book to "错题", Glyph.Ask to "助手", Glyph.Cards to "复习", Glyph.Calendar to "统计", Glyph.Person to "我的"),
                    nav.tab,
                ) {
                    // 在当前栏再点一下：回到这一栏的首页（书架 / 助手首页）
                    if (it == nav.tab && it == Tabs.QUESTIONS) nav.book = null
                    if (it == nav.tab && it == Tabs.ASSISTANT) nav.thread = null
                    nav.tab = it
                }
            }
            AnimatedContent(
                targetState = nav.stack.lastOrNull(),
                transitionSpec = {
                    if (reduce) fadeIn(androidx.compose.animation.core.tween(0)) togetherWith fadeOut(androidx.compose.animation.core.tween(0))
                    else (slideInHorizontally { it / 3 } + fadeIn(androidx.compose.animation.core.tween(Motion.mediumMs))) togetherWith fadeOut(androidx.compose.animation.core.tween(Motion.fastMs))
                },
                label = "route",
            ) { r ->
                if (r != null) Box(Modifier.fillMaxSize().background(c.paper)) {
                    when (r) {
                        is Route.Edit -> EditScreen(r.id, r.shared, r.camera, r.subject)
                        is Route.Detail -> DetailScreen(r.id, r.chat, r.autoAsk)
                        is Route.Review -> ReviewSession(r.mode)
                        is Route.Export -> ExportScreen(r.ids)
                        Route.Exam -> ExamScreen()
                        Route.Subjects -> SubjectsScreen()
                        is Route.Settings -> SettingsScreen(r.section)
                        is Route.Channel -> ChannelScreen(r.id)
                    }
                }
            }
            // 全新安装：一次性勾选这学期的课程（盖在主界面上，主界面照常组合）
            if (repo.subjectsNeedSetup) SubjectSetupOverlay()
            FlashHost(nav, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = Size.tabBar + Space.s16))
        }
    }
}
