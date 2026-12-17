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
    companion object { const val EXTRA_OPEN = "open"; const val EXTRA_TAB = "tab" }
    private val nav = Nav()
    private val repo get() = (application as CuotiApp).repo

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        if (repo.prefs.signedIn) repo.requestSync()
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
                if (repo.prefs.signedIn) { repo.prefs.syncError = ""; nav.say("已登录，正在同步"); repo.requestSync() }
            }.onFailure { repo.prefs.syncError = authError(it) }
        }
        val nbLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r: ActivityResult ->
            runCatching {
                val res = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data)
                repo.prefs.notebookAuthorized = res.accessToken != null
                if (repo.prefs.notebookAuthorized) { repo.prefs.notebookError = ""; nav.say("笔记本已授权"); repo.requestSync() }
            }.onFailure { repo.prefs.notebookError = authError(it) }
        }
        val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 33 && repo.prefs.reminderEnabled) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        nav.signIn = {
            lifecycleScope.launch {
                runCatching { GoogleAuth.authorize(this@MainActivity, GoogleAuth.DRIVE, repo.prefs.account) }
                    .onSuccess { res ->
                        if (res.hasResolution()) driveLauncher.launch(IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build())
                        else {
                            repo.prefs.signedIn = true; GoogleAuth.emailOf(res)?.let { repo.prefs.account = it }
                            repo.prefs.syncError = ""; nav.say("已登录，正在同步"); repo.requestSync()
                        }
                    }
                    .onFailure { repo.prefs.syncError = authError(it) }
            }
        }
        nav.signOut = {
            lifecycleScope.launch {
                runCatching { repo.driveToken()?.let { GoogleAuth.invalidate(this@MainActivity, it) } }
                repo.prefs.signedIn = false; repo.prefs.notebookAuthorized = false; nav.say("已退出，本地错题仍保留")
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

        BackHandler(enabled = nav.stack.isNotEmpty()) { nav.pop() }
        BackHandler(enabled = nav.stack.isEmpty() && nav.tab != 0) { nav.tab = 0 }

        val reduce = LocalReduceMotion.current
        Box(Modifier.fillMaxSize().background(c.paper)) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) {
                    when (nav.tab) {
                        0 -> QuestionsScreen()
                        1 -> ReviewTab()
                        2 -> StatsScreen()
                        else -> MeScreen()
                    }
                }
                TabBar(
                    listOf(Glyph.Book to "错题", Glyph.Cards to "复习", Glyph.Calendar to "统计", Glyph.Person to "我的"),
                    nav.tab,
                ) { nav.tab = it }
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
                        is Route.Edit -> EditScreen(r.id)
                        is Route.Detail -> DetailScreen(r.id)
                        is Route.Review -> ReviewSession(r.mode)
                        is Route.Export -> ExportScreen(r.ids)
                        Route.Exam -> ExamScreen()
                    }
                }
            }
            FlashHost(nav, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = Size.tabBar + Space.s16))
        }
    }
}
