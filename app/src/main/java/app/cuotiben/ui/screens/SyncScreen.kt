package app.cuotiben.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.cuotiben.BuildConfig
import app.cuotiben.data.Backends
import app.cuotiben.data.Prefs
import app.cuotiben.sync.AiProbe
import app.cuotiben.sync.BaiduPanFolder
import app.cuotiben.sync.CloudError
import app.cuotiben.sync.WebDavFolder
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*

/** 同步状态一句话（「我的」和同步页共用）。 */
fun syncStatusText(p: Prefs, dirty: Int): String = when {
    p.syncing -> "正在同步…"
    p.migrateFrom.isNotEmpty() -> "等着从「${Backends.label(p.migrateFrom)}」搬数据"
    p.lastSync == 0L -> "还没同步过"
    dirty > 0 -> "$dirty 道题等着上传 · 有网会自动传"
    else -> "都已同步 · " + SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(p.lastSync))
}

/** 「我的 › 同步」：当前状态 → 同步到哪里（一次一个）→ 文件备份（即将推出）。 */
@Composable
fun ColumnScope.SyncSettings() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val dirty by repo.dirtyCount.collectAsState(initial = 0)
    val cur = p.syncBackend
    HText(if (p.syncReady) Backends.label(cur) else "还没开启同步", Type.detailTitle, maxLines = 2)
    if (p.syncReady) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (p.syncAccount.isNotEmpty()) HText(p.syncAccount, Type.rowTitle, maxLines = 1)
                HText(syncStatusText(p, dirty), Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
            }
            if (p.syncing) LoadingDots() else RoundKey(Glyph.Sync, "立即同步", label = "立即同步") { repo.requestSync(); nav.say("开始同步") }
        }
    } else HText("选一个地方存错题，换手机、重装都不丢；每小时自动同步，改了题也会马上传。", Type.aside, color = c.secondary)
    if (p.syncError.isNotEmpty()) { Spacer(Modifier.height(Space.s10)); SyncErrorLine(p.syncError) }
    if (p.migrateFrom.isNotEmpty() && p.syncError.isNotEmpty()) TextLink("不搬了，只用这台手机上的数据", Modifier.align(Alignment.Start)) { repo.skipMigration(); nav.say("好的，只传这台手机上的数据") }

    SectionHead("同步到哪里", "一次用一个")
    HatchSheet {
        Backends.all.forEachIndexed { i, id ->
            if (i > 0) Hairline()
            // 全新安装还没设置过：默认后端不打勾、不写「需要重新设置」
            BackendRow(id, current = id == cur && (p.syncReady || p.lastSync > 0L))
        }
    }

    SectionHead("文件备份", "即将推出")
    HatchSheet {
        val soon = { nav.say("即将推出：整个错题本（含图片）打包成一个文件，存到手机或网盘 App") }
        SoonRow("导出备份文件", "存到手机、夸克、百度网盘等任意位置", soon)
        Hairline()
        SoonRow("从备份文件恢复", "按修改时间合并，不覆盖更新的", soon)
    }
}

@Composable
private fun BackendRow(id: String, current: Boolean) {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val available = id != Backends.BAIDU || Backends.baiduAvailable
    val aside = when {
        !available -> "即将支持"
        current && p.syncReady -> "正在用"
        current -> "正在用 · 需要重新设置"
        p.backendReady(id) -> "已设置，点开可以改用"
        id == Backends.GDRIVE -> "存在应用专属空间，网盘里看不到"
        id == Backends.WEBDAV -> "坚果云、Nextcloud、群晖都行"
        else -> "存在「我的应用数据」里"
    }
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch)
            .then(if (available) Modifier.press { nav.push(Route.Settings("sync-$id")) } else Modifier)
            .semantics(mergeDescendants = true) { contentDescription = Backends.label(id) + "，" + aside }
            .padding(horizontal = Space.s10, vertical = Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMarker(if (current) Mark.Done else Mark.Todo)
        Spacer(Modifier.width(Space.s12))
        Column(Modifier.weight(1f)) {
            HText(Backends.label(id), Type.rowTitle, color = if (available) c.ink else c.secondary, maxLines = 1)
            HText(aside, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary, maxLines = 1)
        }
        if (available) GlyphIcon(Glyph.Chevron, tint = c.secondary)
    }
}

@Composable
private fun SoonRow(title: String, aside: String, onClick: () -> Unit) {
    val c = LocalHatch.current
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch).press(onClick = onClick).padding(horizontal = Space.s10, vertical = Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            HText(title, Type.rowTitle, color = c.secondary, maxLines = 1)
            HText(aside, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.faint, maxLines = 1)
        }
        HText("即将推出", Type.capsZh, color = c.secondary)
    }
}

/** 换到 [id]：旧的配好过、同步过，就问一句要不要把旧数据搬过来（默认搬）。 */
@Composable
private fun ColumnScope.SwitchOption(id: String, migrate: Boolean, onMigrate: (Boolean) -> Unit) {
    val p = LocalRepo.current.prefs
    val old = p.syncBackend
    if (old != id && p.lastSync > 0L && p.backendReady(old)) {
        Toggle("把「${Backends.label(old)}」里的数据搬过来", "一次性，题目、对话和图片都搬；搬完就只用新的", migrate) { onMigrate(it) }
    }
}

private fun canMigrate(p: Prefs, to: String) = p.syncBackend != to && p.lastSync > 0L && p.backendReady(p.syncBackend)

/** 一个后端的设置页：「sync-gdrive」「sync-webdav」「sync-baidu」。 */
@Composable
fun ColumnScope.BackendSettings(id: String) {
    when (id) {
        Backends.GDRIVE -> DriveSettings()
        Backends.WEBDAV -> WebDavSettings()
        else -> BaiduSettings()
    }
}

@Composable
private fun ColumnScope.DriveSettings() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    var migrate by remember { mutableStateOf(true) }
    var otherAccount by remember { mutableStateOf(false) }
    val current = p.syncBackend == Backends.GDRIVE
    HText("Google Drive", Type.detailTitle)
    HText("存在 Google Drive 的应用专属空间（网盘文件列表里看不到属于正常）。", Type.aside, color = c.secondary)
    Spacer(Modifier.height(Space.s14))
    if (p.signedIn) {
        HText(p.account, Type.rowTitle, maxLines = 1)
        HText(if (current) "正在用它同步" else "已登录", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
        if (!current) { Spacer(Modifier.height(Space.s10)); SwitchOption(Backends.GDRIVE, migrate) { migrate = it } }
        TextLink("退出登录", Modifier.align(Alignment.Start)) { nav.signOut() }
        Spacer(Modifier.height(Space.s14))
        if (!current) PrimaryButton("改用 Google Drive 同步") {
            repo.switchBackend(Backends.GDRIVE, migrate && canMigrate(p, Backends.GDRIVE)); nav.pop(); nav.say("已改用 Google Drive，正在同步")
        }
    } else {
        if (p.syncError.isNotEmpty() && current) { SyncErrorLine(p.syncError); Spacer(Modifier.height(Space.s10)) }
        if (!otherAccount) TextLink(if (p.account.isBlank()) "指定要用的账号" else "用的是 ${p.account}，换一个", Modifier.align(Alignment.Start)) { otherAccount = true }
        else {
            LineField("Google 账号", p.account, { p.account = it.trim() }, singleLine = true, keyboard = KeyboardType.Email)
            HText("留空的话，登录时在手机上的账号里选。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
        }
        Spacer(Modifier.height(Space.s14))
        PrimaryButton("登录 Google 账号") {
            // 登录成功后才切过来（登录失败不影响现在用的同步）
            repo.pendingDriveSwitch = if (current) null else canMigrate(p, Backends.GDRIVE)
            nav.signIn()
        }
    }
}

@Composable
private fun ColumnScope.WebDavSettings() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf(p.davPass()) }
    var showPass by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var migrate by remember { mutableStateOf(true) }
    var advanced by remember { mutableStateOf(false) }
    val current = p.syncBackend == Backends.WEBDAV
    val jgy = p.davUrl.trimEnd('/') == WebDavFolder.JIANGUOYUN.trimEnd('/')
    fun changed() { p.davOk = false; result = null; err = null }

    HText(if (jgy) "坚果云" else "WebDAV", Type.detailTitle)
    HText("数据放在「${p.davFolder.ifBlank { WebDavFolder.DEFAULT_FOLDER }}」文件夹里，网盘里能看到。", Type.aside, color = c.secondary)
    LineField("服务器地址", p.davUrl, { p.davUrl = it; changed() }, placeholder = WebDavFolder.JIANGUOYUN, singleLine = true, keyboard = KeyboardType.Uri, style = Type.rowTitle)
    LineField("账号", p.davUser, { p.davUser = it; changed() }, placeholder = if (jgy) "坚果云登录邮箱" else "用户名", singleLine = true, keyboard = KeyboardType.Email, style = Type.rowTitle)
    Row(verticalAlignment = Alignment.Bottom) {
        LineField("应用密码", pass, { pass = it; p.setDavPass(it); changed() }, Modifier.weight(1f), singleLine = true, password = !showPass, style = Type.rowTitle)
        Spacer(Modifier.width(Space.s10))
        TextLink(if (showPass) "隐藏" else "显示") { showPass = !showPass }
    }
    if (jgy) HText("坚果云网页版：账户信息 › 安全选项 › 第三方应用管理 › 添加应用，生成的就是应用密码（不是登录密码）。", Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
    SettingRow("文件夹", if (advanced) "收起" else p.davFolder.ifBlank { WebDavFolder.DEFAULT_FOLDER }) { advanced = !advanced }
    if (advanced) LineField("文件夹名", p.davFolder, { p.davFolder = it; changed() }, placeholder = WebDavFolder.DEFAULT_FOLDER, singleLine = true, style = Type.rowTitle)
    if (!current && p.backendReady(Backends.WEBDAV)) SwitchOption(Backends.WEBDAV, migrate) { migrate = it }
    Spacer(Modifier.height(Space.s10))
    result?.let { LiveLabel(it) }
    err?.let { ErrorLine(it) }
    if (current && p.syncError.isNotEmpty() && err == null) SyncErrorLine(p.syncError)
    Spacer(Modifier.height(Space.s14))
    val filled = p.davUrl.startsWith("http") && p.davUser.isNotBlank() && pass.isNotEmpty()
    val label = when {
        !filled -> "先填好账号和应用密码"
        current -> "测试连接"
        p.davOk -> "改用${if (jgy) "坚果云" else " WebDAV "}同步"
        else -> "测试并改用${if (jgy) "坚果云" else " WebDAV "}同步"
    }
    PrimaryButton(label, enabled = filled, loading = testing) {
        testing = true; err = null; result = null
        scope.launch {
            val r = runCatching { repo.testWebDav() }
            testing = false
            r.onSuccess { ms ->
                result = "连接正常 · $ms ms"
                if (!current) {
                    repo.switchBackend(Backends.WEBDAV, migrate && canMigrate(p, Backends.WEBDAV))
                    nav.pop(); nav.say("已改用${if (jgy) "坚果云" else " WebDAV"}，正在同步")
                } else repo.requestSync()
            }.onFailure { e -> err = (e as? CloudError)?.friendly ?: AiProbe.friendly(e) }
        }
    }
}

@Composable
private fun ColumnScope.BaiduSettings() {
    val repo = LocalRepo.current; val nav = LocalNav.current; val c = LocalHatch.current
    val p = repo.prefs
    var auth by remember { mutableStateOf(false) }
    var migrate by remember { mutableStateOf(true) }
    val current = p.syncBackend == Backends.BAIDU
    val authed = p.backendReady(Backends.BAIDU)
    HText("百度网盘", Type.detailTitle)
    HText("存在网盘的「我的应用数据 › ${BuildConfig.BAIDU_APP_DIR}」里。授权 30 天有效，过期后点一下重新授权。", Type.aside, color = c.secondary)
    Spacer(Modifier.height(Space.s14))
    if (!Backends.baiduAvailable) {
        HText("即将支持", Type.rowTitle)
    } else {
        if (authed) {
            val days = ((p.baiduExpires - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0)
            LiveLabel("已授权 · $days 天后需要重新授权")
            Spacer(Modifier.height(Space.s10))
            if (!current) SwitchOption(Backends.BAIDU, migrate) { migrate = it }
            if (current && p.syncError.isNotEmpty()) SyncErrorLine(p.syncError)
            Spacer(Modifier.height(Space.s14))
            if (!current) PrimaryButton("改用百度网盘同步") { repo.switchBackend(Backends.BAIDU, migrate && canMigrate(p, Backends.BAIDU)); nav.pop(); nav.say("已改用百度网盘，正在同步") }
            else PrimaryButton("重新授权") { auth = true }
        } else {
            if (p.baiduToken().isNotEmpty()) { ErrorLine("授权过期了，重新授权一下"); Spacer(Modifier.height(Space.s14)) }
            PrimaryButton("授权百度网盘") { auth = true }
        }
    }
    if (auth) BaiduAuthDialog(
        onDone = { token, sec ->
            auth = false
            repo.saveBaiduToken(token, sec)
            nav.say("百度网盘已授权")
            if (current) repo.requestSync()
        },
        onDismiss = { auth = false },
    )
}

/** 百度网盘授权（简化模式）：应用内网页登录同意，跳到 login_success#access_token=… 时取出令牌。未对真实服务测试。 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BaiduAuthDialog(onDone: (String, Long) -> Unit, onDismiss: () -> Unit) {
    val c = LocalHatch.current
    var done by remember { mutableStateOf(false) }
    fun check(url: String?): Boolean {
        val r = url?.let { BaiduPanFolder.parseCallback(it) } ?: return false
        if (!done) { done = true; onDone(r.first, r.second) }
        return true
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(c.paper)) {
            DetailHeader("百度网盘授权", onDismiss, Glyph.Close)
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = check(request?.url?.toString())
                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) { check(url) }
                            override fun onPageFinished(view: WebView?, url: String?) { check(url) }
                        }
                        loadUrl(BaiduPanFolder.authorizeUrl(BuildConfig.BAIDU_APP_KEY))
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}


/** 同步出错：需要登录 Google 时按钮直接拉起登录（后台拿不到授权界面，只重试是没用的）。 */
@Composable
internal fun SyncErrorLine(text: String) {
    val repo = LocalRepo.current; val nav = LocalNav.current
    if (text.contains("登录 Google") || text.startsWith("授权")) ErrorLine(text, actionLabel = "重新登录") { nav.signIn() }
    else ErrorLine(text) { repo.requestSync(); nav.say("开始同步") }
}
