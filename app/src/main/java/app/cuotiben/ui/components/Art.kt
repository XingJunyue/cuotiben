package app.cuotiben.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cuotiben.data.Subjects
import app.cuotiben.ui.theme.*

// ——————————————————— 图版 ———————————————————

@Composable
fun plateColor(subject: String): Color {
    val c = LocalHatch.current
    val i = Subjects.plateIndex(subject, c.plates.size + 1)
    return if (i >= c.plates.size) c.plateDark else c.plates[i]
}

/** 一道错题 = 一块 3:4 图版。学科决定底色与线描；有照片时作为一张「贴上去的小照片」放在图版下部。 */
@Composable
fun Plate(subject: String, serial: Int?, modifier: Modifier = Modifier, thumb: ImageBitmap? = null, small: Boolean = false, radius: Dp = Size.rPlate) {
    val c = LocalHatch.current
    val ground = plateColor(subject)
    val dark = Subjects.plateIndex(subject, c.plates.size + 1) >= c.plates.size
    val line = if (dark) c.butter else LightHatch.ink
    val fill = if (dark) c.plateDarkSubject else LightHatch.plateSubject
    val shape = RoundedCornerShape(radius)
    Box(
        modifier.warmShadow(radius, Elevation.plateAlpha, Elevation.plateY, Elevation.plateBlur, soft = false)
            .clip(shape).background(ground).border(Size.plateEdge, LightHatch.ink.copy(alpha = Size.plateEdgeAlpha), shape),
    ) {
        if (!small) {
            Box(Modifier.fillMaxSize().padding(Size.plateInset).border(Size.keyline, line.copy(alpha = Size.keylineAlpha), RoundedCornerShape(radius / 2)))
            if (serial != null) HText("No. $serial", Type.serial, color = line, modifier = Modifier.align(Alignment.TopCenter).padding(top = Space.s12), align = TextAlign.Center)
        }
        val art = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(if (small) 1f else 0.68f).padding(if (small) Space.xs else Space.s12)
        if (thumb != null && !small) {
            Box(art, contentAlignment = Alignment.Center) {
                Box(Modifier.rotate(2.5f).background(LightHatch.sticker).padding(Space.xs)) {
                    Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth(0.92f).aspectRatio(1f))
                }
            }
        } else {
            Canvas(art) { drawSubjectArt(Subjects.art(subject), line, fill, LightHatch.butter, small) }
        }
    }
}

enum class Art { Ruler, Scroll, Book, Atom, Flask, Leaf, Globe, Pencil }

/** 线描：墨线 1.75dp 圆头，黄油色错位印在下面，阴面平行排线。 */
fun DrawScope.drawSubjectArt(a: Art, line: Color, fill: Color, butter: Color, small: Boolean) {
    val s = minOf(size.width, size.height)
    val ox = (size.width - s) / 2; val oy = (size.height - s) / 2
    val sw = (if (small) 1.2.dp else Size.lineArt).toPx()
    val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun P(b: Path.(Float) -> Unit) = Path().apply { b(s / 100f) }
    fun Path.m(x: Float, y: Float, u: Float) = moveTo(ox + x * u, oy + y * u)
    fun Path.l(x: Float, y: Float, u: Float) = lineTo(ox + x * u, oy + y * u)
    fun Path.q(x1: Float, y1: Float, x: Float, y: Float, u: Float) = quadraticBezierTo(ox + x1 * u, oy + y1 * u, ox + x * u, oy + y * u)
    val shift = Offset(s * 0.04f, s * 0.035f)
    fun body(p: Path) {
        translate(shift.x, shift.y) { drawPath(p, butter) }
        drawPath(p, fill)
    }
    fun hatch(p: Path, fromX: Float) {
        if (small) return
        clipPath(p) {
            var x = ox + fromX * s / 100f - s
            val gap = s * 0.06f
            while (x < ox + s * 1.2f) { drawLine(line, Offset(x, oy + s), Offset(x + s * 0.65f, oy), sw * 0.55f); x += gap }
        }
    }
    when (a) {
        Art.Ruler -> {
            val t = P { u -> m(14f, 86f, u); l(86f, 86f, u); l(14f, 20f, u); close() }
            val hole = P { u -> m(28f, 76f, u); l(58f, 76f, u); l(28f, 48f, u); close() }
            body(t); hatch(P { u -> m(50f, 86f, u); l(86f, 86f, u); l(50f, 53f, u); close() }, 50f)
            drawPath(t, line, style = st); drawPath(hole, fill); drawPath(hole, line, style = st)
            if (!small) for (i in 0..5) { val x = 22f + i * 11f; drawLine(line, Offset(ox + x * s / 100, oy + 86f * s / 100), Offset(ox + x * s / 100, oy + 80f * s / 100), sw * 0.7f, StrokeCap.Round) }
        }
        Art.Scroll -> {
            val p = P { u -> m(24f, 18f, u); l(76f, 18f, u); l(76f, 84f, u); l(24f, 84f, u); close() }
            body(p); drawPath(p, line, style = st)
            drawRoundRect(line, Offset(ox + 18f * s / 100, oy + 12f * s / 100), GSize(64f * s / 100, 9f * s / 100), CornerRadius(4f * s / 100), style = st)
            drawRoundRect(line, Offset(ox + 18f * s / 100, oy + 81f * s / 100), GSize(64f * s / 100, 9f * s / 100), CornerRadius(4f * s / 100), style = st)
            if (!small) for (i in 0..3) { val x = 36f + i * 9f; drawLine(line, Offset(ox + x * s / 100, oy + 28f * s / 100), Offset(ox + x * s / 100, oy + (70f - i * 8f) * s / 100), sw * 0.8f, StrokeCap.Round) }
        }
        Art.Book -> {
            val p = P { u -> m(50f, 30f, u); q(32f, 20f, 10f, 24f, u); l(10f, 80f, u); q(32f, 76f, 50f, 86f, u); q(68f, 76f, 90f, 80f, u); l(90f, 24f, u); q(68f, 20f, 50f, 30f, u); close() }
            body(p); hatch(P { u -> m(50f, 30f, u); q(68f, 20f, 90f, 24f, u); l(90f, 80f, u); q(68f, 76f, 50f, 86f, u); close() }, 60f)
            drawPath(p, line, style = st)
            drawLine(line, Offset(ox + 50f * s / 100, oy + 30f * s / 100), Offset(ox + 50f * s / 100, oy + 86f * s / 100), sw, StrokeCap.Round)
            if (!small) for (i in 0..2) { val y = 40f + i * 10f; drawLine(line, Offset(ox + 20f * s / 100, oy + y * s / 100), Offset(ox + 40f * s / 100, oy + (y + 2f) * s / 100), sw * 0.7f, StrokeCap.Round) }
        }
        Art.Atom -> {
            val c0 = Offset(ox + 50f * s / 100, oy + 54f * s / 100)
            translate(shift.x, shift.y) { drawCircle(butter, s * 0.17f, c0) }
            drawCircle(fill, s * 0.17f, c0)
            for (deg in listOf(0f, 60f, 120f)) rotate(deg, c0) {
                drawOval(line, Offset(c0.x - s * 0.40f, c0.y - s * 0.14f), GSize(s * 0.80f, s * 0.28f), style = st)
            }
            drawCircle(line, s * 0.07f, c0)
        }
        Art.Flask -> {
            val p = P { u -> m(40f, 14f, u); l(60f, 14f, u); l(60f, 38f, u); l(84f, 82f, u); q(86f, 88f, 80f, 88f, u); l(20f, 88f, u); q(14f, 88f, 16f, 82f, u); l(40f, 38f, u); close() }
            body(p)
            val liquid = P { u -> m(29f, 62f, u); l(71f, 62f, u); l(84f, 82f, u); q(86f, 88f, 80f, 88f, u); l(20f, 88f, u); q(14f, 88f, 16f, 82f, u); close() }
            hatch(liquid, 30f)
            drawPath(p, line, style = st)
            drawLine(line, Offset(ox + 36f * s / 100, oy + 14f * s / 100), Offset(ox + 64f * s / 100, oy + 14f * s / 100), sw, StrokeCap.Round)
            if (!small) { drawCircle(line, s * 0.025f, Offset(ox + 47f * s / 100, oy + 50f * s / 100), style = st); drawCircle(line, s * 0.018f, Offset(ox + 54f * s / 100, oy + 42f * s / 100), style = st) }
        }
        Art.Leaf -> {
            val p = P { u -> m(20f, 84f, u); q(14f, 30f, 80f, 16f, u); q(90f, 70f, 20f, 84f, u); close() }
            body(p); hatch(P { u -> m(20f, 84f, u); l(80f, 16f, u); q(90f, 70f, 20f, 84f, u); close() }, 55f)
            drawPath(p, line, style = st)
            drawPath(P { u -> m(20f, 84f, u); q(48f, 54f, 74f, 24f, u) }, line, style = st)
        }
        Art.Globe -> {
            val c0 = Offset(ox + 50f * s / 100, oy + 50f * s / 100); val r = s * 0.34f
            translate(shift.x, shift.y) { drawCircle(butter, r, c0) }
            drawCircle(fill, r, c0); drawCircle(line, r, c0, style = st)
            drawOval(line, Offset(c0.x - r * 0.45f, c0.y - r), GSize(r * 0.9f, r * 2), style = st)
            drawLine(line, Offset(c0.x - r, c0.y), Offset(c0.x + r, c0.y), sw, StrokeCap.Round)
        }
        Art.Pencil -> drawPencil(line, fill, butter, sw, ox, oy, s)
    }
    if (!small) sparkle(line, Offset(ox + 88f * s / 100, oy + 12f * s / 100), s * 0.05f, sw * 0.7f)
}

fun DrawScope.drawPencil(line: Color, fill: Color, butter: Color, sw: Float, ox: Float = 0f, oy: Float = 0f, s: Float = minOf(size.width, size.height)) {
    val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val u = s / 100f
    val body = Path().apply { moveTo(ox + 40 * u, oy + 6 * u); lineTo(ox + 60 * u, oy + 6 * u); lineTo(ox + 60 * u, oy + 72 * u); lineTo(ox + 50 * u, oy + 94 * u); lineTo(ox + 40 * u, oy + 72 * u); close() }
    translate(s * 0.04f, s * 0.03f) { drawPath(body, butter) }
    drawPath(body, fill); drawPath(body, line, style = st)
    drawLine(line, Offset(ox + 40 * u, oy + 72 * u), Offset(ox + 60 * u, oy + 72 * u), sw)
    drawLine(line, Offset(ox + 40 * u, oy + 18 * u), Offset(ox + 60 * u, oy + 18 * u), sw)
    drawLine(line, Offset(ox + 50 * u, oy + 18 * u), Offset(ox + 50 * u, oy + 72 * u), sw * 0.6f)
    drawPath(Path().apply { moveTo(ox + 46.5f * u, oy + 86 * u); lineTo(ox + 50 * u, oy + 94 * u); lineTo(ox + 53.5f * u, oy + 86 * u); close() }, line)
}

fun DrawScope.sparkle(c: Color, at: Offset, r: Float, sw: Float) {
    for (i in 0 until 4) {
        val a = Math.toRadians(i * 45.0)
        val dx = (r * Math.cos(a)).toFloat(); val dy = (r * Math.sin(a)).toFloat()
        drawLine(c, Offset(at.x - dx, at.y - dy), Offset(at.x + dx, at.y + dy), sw, StrokeCap.Round)
    }
}

// ——————————————————— 涂鸦与小件 ———————————————————

@Composable
fun Pencil(modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Canvas(modifier) { drawPencil(c.ink, c.sticker, c.butter, Size.stroke.toPx()) }
}

@Composable
fun Doodle(a: Art, modifier: Modifier = Modifier, tilt: Float = 0f) {
    val c = LocalHatch.current
    Canvas(modifier.rotate(tilt)) {
        drawSubjectArt(a, c.ink, c.sheet, c.butter, false)
        sparkle(c.ink, Offset(size.width * 0.05f, size.height * 0.85f), size.minDimension * 0.05f, Size.stroke.toPx() * 0.8f)
        for (i in 0..2) drawCircle(c.ink, Size.stroke.toPx() * 0.7f, Offset(size.width * (0.1f + i * 0.06f), size.height * (0.15f + (i % 2) * 0.05f)))
    }
}

@Composable
fun Avatar(modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Canvas(modifier.size(Size.avatar)) {
        val r = size.minDimension / 2 - Size.tabWave.toPx()
        val ctr = center
        drawCircle(c.butter, r * 0.82f, ctr + Offset(r * 0.12f, r * 0.1f))
        drawCircle(c.ink, r, ctr, style = Stroke(Size.tabWave.toPx()))
        // 一张小脸 + 铅笔帽头发
        val sw = Size.stroke.toPx()
        drawArc(c.ink, 200f, 140f, false, Offset(ctr.x - r * 0.5f, ctr.y - r * 0.62f), GSize(r, r * 0.7f), style = Stroke(sw, cap = StrokeCap.Round))
        drawCircle(c.ink, sw * 0.7f, ctr + Offset(-r * 0.22f, r * 0.05f))
        drawCircle(c.ink, sw * 0.7f, ctr + Offset(r * 0.22f, r * 0.05f))
        drawArc(c.ink, 20f, 140f, false, Offset(ctr.x - r * 0.25f, ctr.y + r * 0.05f), GSize(r * 0.5f, r * 0.35f), style = Stroke(sw, cap = StrokeCap.Round))
    }
}

/** 书签丝带：挂在卡片/图版上沿，标记「正在复习的那一个」。 */
@Composable
fun Ribbon(modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Canvas(modifier.size(Size.ribbonW, Size.ribbonH)) {
        val w = size.width; val h = size.height
        val p = Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(w, h); lineTo(w / 2, h * 0.74f); lineTo(0f, h); close() }
        translate(2.dp.toPx(), 1.5.dp.toPx()) { drawPath(p, c.butter) }
        drawPath(p, c.ink, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))
    }
}

// ——————————————————— 数据图 ———————————————————

/** 笔画柱状图：8dp 墨色圆顶柱，空值为细短桩，高亮柱后面错位印一根黄油色。 */
@Composable
fun PenBars(values: List<Float>, labels: List<String>, highlight: Int, modifier: Modifier = Modifier, onTap: ((Int) -> Unit)? = null) {
    val c = LocalHatch.current
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(Size.penChart), verticalAlignment = Alignment.Bottom) {
            values.forEachIndexed { i, v ->
                Box(
                    Modifier.weight(1f).fillMaxHeight().then(if (onTap != null) Modifier.press { onTap(i) } else Modifier),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Canvas(Modifier.width(Size.penBar + 4.dp).fillMaxHeight()) {
                        val bw = Size.penBar.toPx()
                        val x = (size.width - bw) / 2 - 1.5.dp.toPx()
                        if (v <= 0f) {
                            drawRoundRect(c.hairline, Offset(x, size.height - 3.dp.toPx()), GSize(bw, 3.dp.toPx()), CornerRadius(bw / 2))
                        } else {
                            val h = (size.height * v.coerceIn(0.06f, 1f))
                            if (i == highlight) drawRoundRect(c.butter, Offset(x + 3.dp.toPx(), size.height - h + 2.dp.toPx()), GSize(bw, h), CornerRadius(bw / 2))
                            drawRoundRect(c.ink, Offset(x, size.height - h), GSize(bw, h + bw / 2), CornerRadius(bw / 2))
                        }
                    }
                }
            }
        }
        Hairline()
        Row(Modifier.fillMaxWidth().padding(top = Space.s7)) {
            labels.forEach { HText(it, Type.capsSmall, color = c.secondary, modifier = Modifier.weight(1f), maxLines = 1, align = TextAlign.Center) }
        }
    }
}

@Composable
fun HalfGauge(value: Float, number: String, title: String, caps: String, modifier: Modifier = Modifier, tilt: Float = 0f) {
    val c = LocalHatch.current
    Sticker(modifier.width(Size.gaugeSticker), tilt = tilt, radius = Size.rGauge, pad = Space.s14) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(Size.gaugeW, Size.gaugeH + Space.xs), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val sw = Size.gaugeStroke.toPx()
                val tl = Offset(sw / 2, sw / 2); val sz = GSize(size.width - sw, (size.width - sw))
                drawArc(c.hairline, 180f, 180f, false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
                drawArc(c.green, 180f, 180f * value.coerceIn(0f, 1f), false, tl, sz, style = Stroke(sw, cap = StrokeCap.Round))
            }
            HText(number, Type.gaugeFigure)
        }
        Spacer(Modifier.height(Space.s10))
        HText(title, Type.rowTitle.copy(fontSize = Type.smallFigure.fontSize), modifier = Modifier.align(Alignment.CenterHorizontally), align = TextAlign.Center)
        HText(caps, Type.capsSmall, color = c.secondary, modifier = Modifier.align(Alignment.CenterHorizontally), align = TextAlign.Center)
    }
}

@Composable
fun BadgePill(g: Glyph, title: String, aside: String, modifier: Modifier = Modifier, tilt: Float = 0f) {
    val c = LocalHatch.current
    Row(
        modifier.rotate(tilt).height(Size.badgePill).warmShadow(Size.badgePill / 2).clip(Radius.full).background(c.sticker)
            .padding(start = Space.s7 + 1.dp, end = Space.s18),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Size.badge).clip(CircleShape).background(c.green), contentAlignment = Alignment.Center) { GlyphIcon(g, tint = c.sticker, size = Size.glyph) }
        Spacer(Modifier.width(Space.s10))
        Column {
            HText(title, Type.rowTitle)
            HText(aside, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
        }
    }
}

// ——————————————————— 底部栏 ———————————————————

@Composable
fun TabBar(items: List<Pair<Glyph, String>>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val c = LocalHatch.current
    Column(modifier.fillMaxWidth().background(c.paper).navigationBarsPadding()) {
        Canvas(Modifier.fillMaxWidth().height(Space.s7)) {
            val p = Path(); val mid = size.height / 2
            var x = 0f; p.moveTo(0f, mid)
            while (x <= size.width) { p.lineTo(x, mid + 1.6.dp.toPx() * kotlin.math.sin(x.toDouble() / size.width * 6 * Math.PI).toFloat()); x += 2f }
            drawPath(p, c.ink, style = Stroke(Size.tabWave.toPx(), cap = StrokeCap.Round))
        }
        Row(Modifier.fillMaxWidth().height(Size.tabBar)) {
            items.forEachIndexed { i, (g, label) ->
                val on = i == selected
                Column(
                    Modifier.weight(1f).fillMaxHeight().press(role = androidx.compose.ui.semantics.Role.Tab) { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    GlyphIcon(g, tint = if (on) c.ink else c.secondary, size = Size.tabIcon)
                    Spacer(Modifier.height(Space.xs))
                    HText(label, Type.tabBar.copy(fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Medium), color = if (on) c.ink else c.secondary)
                    Spacer(Modifier.height(Space.xs))
                    if (on) Squiggle(Size.tabSquiggle) else Spacer(Modifier.height(Size.squiggleAmp * 2 + Size.stroke * 2))
                }
            }
        }
    }
}
