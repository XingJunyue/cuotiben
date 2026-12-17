package app.cuotiben.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.cuotiben.ui.theme.*
import org.json.JSONObject

// ——————————————————— 芯片 ———————————————————

/** 可选芯片：选中墨底，未选细线。外层保证 48dp 触控高度。 */
@Composable
fun ChoiceChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalHatch.current
    Box(modifier.defaultMinSize(minHeight = Size.touch), contentAlignment = Alignment.Center) {
        Box(
            Modifier.clip(Radius.full).background(if (selected) c.ink else c.sticker)
                .border(Size.hairline, if (selected) c.ink else c.hairline, Radius.full)
                .press(role = Role.Checkbox, onClick = onClick)
                .padding(horizontal = Space.s12, vertical = Space.s7),
        ) { HText(text, Type.aside.copy(fontSize = Type.smallFigure.fontSize, fontStyle = null, fontWeight = if (selected) Type.smallFigure.fontWeight else null), color = if (selected) c.onInk else c.ink, maxLines = 1) }
    }
}

/** 一行芯片（横向可滚，不换行）。 */
@Composable
fun ChipRow(items: List<String>, selected: Set<String>, modifier: Modifier = Modifier, edge: androidx.compose.ui.unit.Dp = Space.none, onToggle: (String) -> Unit) {
    LazyRow(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(Space.s7)) {
        items(items) { t -> ChoiceChip(t, t in selected) { onToggle(t) } }
    }
}

// ——————————————————— 底部拉起的 sheet ———————————————————

/**
 * 从底部拉起的纸页（盖在当前页上）：遮罩点一下或返回键关闭。[fill] = 占满约九成高度（对话用），否则按内容高度。
 */
@Composable
fun BottomSheet(visible: Boolean, onDismiss: () -> Unit, title: String, fill: Boolean = false, trailing: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalHatch.current
    val reduce = LocalReduceMotion.current
    if (visible) BackHandler(onBack = onDismiss)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Elevation.shadowTint.copy(alpha = 0.32f))
                .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss))
        }
        AnimatedVisibility(
            visible, Modifier.align(Alignment.BottomCenter),
            enter = if (reduce) fadeIn() else slideInVertically { it } + fadeIn(),
            exit = if (reduce) fadeOut() else slideOutVertically { it } + fadeOut(),
        ) {
            val shape = RoundedCornerShape(topStart = Size.rGauge, topEnd = Size.rGauge)
            Column(
                Modifier.fillMaxWidth().then(if (fill) Modifier.fillMaxHeight(0.9f) else Modifier.heightIn(max = 640.dp))
                    .clip(shape).background(c.sheet).border(Size.hairline, c.hairline, shape)
                    .clickable(remember { MutableInteractionSource() }, null) {} // 吃掉点击，免得穿透到遮罩
                    .navigationBarsPadding().imePadding(),
            ) {
                Box(Modifier.fillMaxWidth().padding(top = Space.s7), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp, Size.bar).clip(Radius.full).background(c.hairline))
                }
                Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = Space.margin - Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    HText(title, Type.section, modifier = Modifier.weight(1f), maxLines = 1)
                    if (trailing != null) trailing()
                    RoundKey(Glyph.Close, "关闭", onClick = onDismiss)
                }
                content()
            }
        }
    }
}

// ——————————————————— 公式 / Markdown ———————————————————

object Rich {
    private val math = Regex("""\$\$[\s\S]+?\$\$|\$[^$\n]+?\$|\\\([\s\S]+?\\\)|\\\[[\s\S]+?\\\]""")
    private val md = Regex("""(?m)^\s{0,3}(#{1,6}\s|[-*+]\s+\S|\d+[.)]\s+\S|>\s|\|.+\|\s*$)|\*\*[^*\n]+\*\*|`[^`\n]+`""")
    /** 含公式或 Markdown 才走 WebView，纯文字仍用原生文字（轻）。 */
    fun needs(t: String): Boolean = math.containsMatchIn(t) || md.containsMatchIn(t)
}

/** 文字：含 LaTeX（$…$、$$…$$、\(…\)、\[…\]）或 Markdown 时用本地 KaTeX 渲染，否则原样。 */
@Composable
fun RichText(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, color: Color = LocalHatch.current.ink) {
    if (Rich.needs(text)) RichWeb(text, modifier, style, color) else HText(text, style, modifier, color)
}

@Composable
private fun RichWeb(text: String, modifier: Modifier, style: TextStyle, color: Color) {
    val c = LocalHatch.current
    val d = LocalDensity.current
    var h by remember { mutableIntStateOf(0) }
    val fs = style.fontSize.value * d.fontScale
    val lh = (if (style.lineHeight.isSp) style.lineHeight.value else style.fontSize.value * 1.5f) * d.fontScale
    val css = "setStyle('${hex(color)}','${hex(c.secondary)}','${hex(c.hairline)}',$fs,$lh)"
    val estimate = remember(text) { (text.length / 22 + text.count { it == '\n' } + 1).coerceIn(1, 40) * lh }
    AndroidView(
        factory = { ctx -> RichWebView(ctx).also { v -> v.onHeight = { px -> h = px } } },
        update = { v -> v.show(text, css) },
        modifier = modifier.fillMaxWidth().height((if (h > 0) h.toFloat() else estimate).dp),
    )
}

private fun hex(c: Color) = String.format("#%06X", 0xFFFFFF and c.toArgb())

/** 只负责显示的 WebView：本地 assets/rich（KaTeX + marked），不联网、不响应触摸（不抢页面滑动）。 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class RichWebView(ctx: Context) : WebView(ctx) {
    var onHeight: (Int) -> Unit = {}
    private var ready = false
    private var text: String? = null
    private var css = ""
    private var shown: String? = null

    inner class Bridge { @JavascriptInterface fun h(v: Int) { post { if (v > 0) onHeight(v) } } }

    init {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.blockNetworkLoads = true
        isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFocusable = false; isFocusableInTouchMode = false
        addJavascriptInterface(Bridge(), "Android")
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { ready = true; flush() }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
        }
        loadUrl("file:///android_asset/rich/index.html")
    }

    fun show(t: String, style: String) {
        if (t == text && style == css) return
        text = t; css = style; shown = null
        if (ready) flush()
    }

    private fun flush() {
        val t = text ?: return
        if (shown == t) return
        shown = t
        evaluateJavascript("$css;render(${JSONObject.quote(t)})", null)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean = false
    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false
}

// ——————————————————— 大图 ———————————————————

/** 全屏看图：双指缩放、拖动；多张时左右翻。 */
@Composable
fun ImageViewer(images: List<Pair<String, ImageBitmap?>>, start: Int, onClose: () -> Unit) {
    val c = LocalHatch.current
    var i by remember { mutableIntStateOf(start.coerceIn(0, (images.size - 1).coerceAtLeast(0))) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(c.paper)) {
            var scale by remember(i) { mutableFloatStateOf(1f) }
            var offset by remember(i) { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
            val st = rememberTransformableState { z, pan, _ -> scale = (scale * z).coerceIn(1f, 5f); offset = if (scale <= 1f) androidx.compose.ui.geometry.Offset.Zero else offset + pan }
            val bmp = images.getOrNull(i)?.second
            Box(Modifier.fillMaxSize().transformable(st), contentAlignment = Alignment.Center) {
                if (bmp != null) Image(bmp, images[i].first, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
                else LoadingDots()
            }
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = Space.margin - Space.xs, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                RoundKey(Glyph.Close, "关闭", onClick = onClose)
                HText(images.getOrNull(i)?.first ?: "", Type.caps.copy(fontSize = Type.capsZh.fontSize), modifier = Modifier.weight(1f).padding(start = Space.s10), maxLines = 1)
                if (images.size > 1) {
                    RoundKey(Glyph.Left, "上一张") { i = (i - 1 + images.size) % images.size }
                    HText("${i + 1} / ${images.size}", Type.meta, color = c.secondary, modifier = Modifier.padding(horizontal = Space.xs))
                    RoundKey(Glyph.Right, "下一张") { i = (i + 1) % images.size }
                }
            }
        }
    }
}
