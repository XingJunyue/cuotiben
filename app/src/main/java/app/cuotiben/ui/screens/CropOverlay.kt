package app.cuotiben.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.cuotiben.ui.*
import app.cuotiben.ui.components.*
import app.cuotiben.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** 裁剪框（相对图片的 0..1 坐标）的拖动：拖四个角改大小，拖框内移动。纯函数，便于测试。 */
object CropMath {
    const val MIN = 0.08f

    /** 按下的位置 → 0..3 = 左上/右上/右下/左下 角，4 = 框内移动，-1 = 不动。[slop] 为角的触控半径（同样是 0..1 坐标）。 */
    fun pick(r: Rect, p: Offset, slopX: Float, slopY: Float): Int {
        val corners = listOf(Offset(r.left, r.top), Offset(r.right, r.top), Offset(r.right, r.bottom), Offset(r.left, r.bottom))
        val i = corners.indexOfFirst { abs(it.x - p.x) <= slopX && abs(it.y - p.y) <= slopY }
        return if (i >= 0) i else if (r.contains(p)) 4 else -1
    }

    fun drag(r: Rect, handle: Int, dx: Float, dy: Float): Rect = when (handle) {
        0 -> Rect((r.left + dx).coerceIn(0f, r.right - MIN), (r.top + dy).coerceIn(0f, r.bottom - MIN), r.right, r.bottom)
        1 -> Rect(r.left, (r.top + dy).coerceIn(0f, r.bottom - MIN), (r.right + dx).coerceIn(r.left + MIN, 1f), r.bottom)
        2 -> Rect(r.left, r.top, (r.right + dx).coerceIn(r.left + MIN, 1f), (r.bottom + dy).coerceIn(r.top + MIN, 1f))
        3 -> Rect((r.left + dx).coerceIn(0f, r.right - MIN), r.top, r.right, (r.bottom + dy).coerceIn(r.top + MIN, 1f))
        4 -> {
            val x = dx.coerceIn(-r.left, 1f - r.right); val y = dy.coerceIn(-r.top, 1f - r.bottom)
            Rect(r.left + x, r.top + y, r.right + x, r.bottom + y)
        }
        else -> r
    }

    /** 0..1 的框 → 像素矩形（至少 1px，不越界）。 */
    fun pixels(r: Rect, w: Int, h: Int): android.graphics.Rect {
        val l = (r.left * w).roundToInt().coerceIn(0, w - 1); val t = (r.top * h).roundToInt().coerceIn(0, h - 1)
        val rr = (r.right * w).roundToInt().coerceIn(l + 1, w); val b = (r.bottom * h).roundToInt().coerceIn(t + 1, h)
        return android.graphics.Rect(l, t, rr, b)
    }
}

/**
 * 录题流程里的裁剪页（盖在添加页上）：拖角裁剪、90° 旋转，点「用这张」后返回裁好的图片（文件 Uri + 位图，位图用于识字）。
 */
@Composable
fun CropOverlay(uri: Uri, groupLabel: String, remaining: Int, onDone: (Uri, Bitmap) -> Unit, onCancel: () -> Unit) {
    val repo = LocalRepo.current; val c = LocalHatch.current
    val scope = rememberCoroutineScope()
    var src by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    var img by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    var rect by remember(uri) { mutableStateOf(Rect(0.04f, 0.04f, 0.96f, 0.96f)) }
    var busy by remember { mutableStateOf(false) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val d = LocalDensity.current
    LaunchedEffect(uri) {
        val b = withContext(Dispatchers.IO) { repo.images.decodeUri(uri) }
        if (b == null) failed = true else { src = b; img = b.asImageBitmap() }
    }
    androidx.activity.compose.BackHandler(onBack = onCancel)

    Column(Modifier.fillMaxSize().background(c.paper).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }) {
        DetailHeader("裁剪 · $groupLabel" + if (remaining > 1) "（还有 ${remaining - 1} 张）" else "", onCancel, Glyph.Close) {
            RoundKey(Glyph.Rotate, "旋转 90°") {
                val b = src ?: return@RoundKey
                val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f) }, true)
                src = r; img = r.asImageBitmap()
                // 框跟着转：(x, y) → (1 - y, x)
                rect = Rect(1f - rect.bottom, rect.left, 1f - rect.top, rect.right)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(Space.margin).onSizeChanged { box = it }, contentAlignment = Alignment.Center) {
            val bmp = img
            if (failed) HText("这张图片打不开，换一张试试", Type.aside, color = c.secondary)
            else if (bmp == null || box == IntSize.Zero) LoadingDots()
            else {
                val scale = minOf(box.width / bmp.width.toFloat(), box.height / bmp.height.toFloat())
                val dw = bmp.width * scale; val dh = bmp.height * scale
                val wDp = with(d) { dw.toDp() }; val hDp = with(d) { dh.toDp() }
                val slop = with(d) { Size.touch.toPx() } / 2
                var handle by remember { mutableIntStateOf(-1) }
                Canvas(
                    Modifier.size(wDp, hDp).pointerInput(bmp, dw, dh) {
                        detectDragGestures(
                            onDragStart = { p -> handle = CropMath.pick(rect, Offset(p.x / dw, p.y / dh), slop / dw, slop / dh) },
                            onDragEnd = { handle = -1 }, onDragCancel = { handle = -1 },
                        ) { ch, delta -> ch.consume(); rect = CropMath.drag(rect, handle, delta.x / dw, delta.y / dh) }
                    },
                ) {
                    drawImage(bmp, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), dstOffset = IntOffset.Zero)
                    val r = Rect(rect.left * size.width, rect.top * size.height, rect.right * size.width, rect.bottom * size.height)
                    val dim = c.paper.copy(alpha = 0.62f)
                    drawRect(dim, Offset.Zero, androidx.compose.ui.geometry.Size(size.width, r.top))
                    drawRect(dim, Offset(0f, r.bottom), androidx.compose.ui.geometry.Size(size.width, size.height - r.bottom))
                    drawRect(dim, Offset(0f, r.top), androidx.compose.ui.geometry.Size(r.left, r.height))
                    drawRect(dim, Offset(r.right, r.top), androidx.compose.ui.geometry.Size(size.width - r.right, r.height))
                    val sw = Size.stroke.toPx()
                    drawRect(c.ink, r.topLeft, r.size, style = Stroke(sw))
                    // 三分线（细）
                    for (k in 1..2) {
                        drawLine(c.ink.copy(alpha = 0.35f), Offset(r.left + r.width * k / 3, r.top), Offset(r.left + r.width * k / 3, r.bottom), Size.hairline.toPx())
                        drawLine(c.ink.copy(alpha = 0.35f), Offset(r.left, r.top + r.height * k / 3), Offset(r.right, r.top + r.height * k / 3), Size.hairline.toPx())
                    }
                    val hr = Size.statusDot.toPx()
                    for (p in listOf(r.topLeft, r.topRight, r.bottomRight, r.bottomLeft)) {
                        drawCircle(c.butter, hr, p); drawCircle(c.ink, hr, p, style = Stroke(sw))
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = Space.margin).navigationBarsPadding().padding(bottom = Space.s12), horizontalAlignment = Alignment.CenterHorizontally) {
            HText("拖四个角框住题目；裁完会自动识别文字", Type.aside, color = c.secondary, modifier = Modifier.padding(bottom = Space.s7))
            PrimaryButton("用这张", enabled = src != null, loading = busy) {
                val b = src ?: return@PrimaryButton
                busy = true
                scope.launch {
                    val out = withContext(Dispatchers.IO) {
                        runCatching {
                            val px = CropMath.pixels(rect, b.width, b.height)
                            val cut = Bitmap.createBitmap(b, px.left, px.top, px.width(), px.height())
                            Uri.fromFile(repo.images.saveCapture(cut)) to cut
                        }.getOrNull()
                    }
                    busy = false
                    if (out != null) onDone(out.first, out.second) else failed = true
                }
            }
        }
    }
}

