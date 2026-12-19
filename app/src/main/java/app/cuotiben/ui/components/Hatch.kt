package app.cuotiben.ui.components

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cuotiben.ui.theme.*
import kotlin.math.PI
import kotlin.math.sin

// ——————————————————— 文字 ———————————————————

@Composable
fun HText(
    text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = LocalHatch.current.ink,
    maxLines: Int = Int.MAX_VALUE, align: TextAlign? = null,
) {
    androidx.compose.foundation.text.BasicText(
        text = zhMixed(text, style), modifier = modifier,
        style = style.copy(color = color, textAlign = align ?: TextAlign.Start),
        maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    )
}

// ——————————————————— 阴影 / 按压 ———————————————————

/** 暖色柔和投影（tint #38332C），只给「贴上去」的东西：图版、贴纸、浮动按钮。 */
fun Modifier.warmShadow(radius: Dp, alpha: Float = Elevation.stickerAlpha, y: Dp = Elevation.stickerY, blur: Dp = Elevation.stickerBlur, soft: Boolean = true) =
    this.drawBehind {
        drawIntoCanvas { cv ->
            val paint = androidx.compose.ui.graphics.Paint()
            val fp = paint.asFrameworkPaint()
            fp.isAntiAlias = true
            fp.color = Elevation.shadowTint.copy(alpha = alpha).toArgb()
            fp.maskFilter = BlurMaskFilter(blur.toPx().coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL)
            val r = radius.toPx()
            cv.nativeCanvas.drawRoundRect(0f, y.toPx(), size.width, size.height + y.toPx(), r, r, fp)
            if (soft) {
                fp.color = Elevation.shadowTint.copy(alpha = Elevation.stickerSoftAlpha).toArgb()
                fp.maskFilter = BlurMaskFilter(1.5.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                cv.nativeCanvas.drawRoundRect(0f, 1.dp.toPx(), size.width, size.height + 1.dp.toPx(), r, r, fp)
            }
        }
    }

@OptIn(ExperimentalFoundationApi::class)
fun Modifier.press(onLongClick: (() -> Unit)? = null, role: Role = Role.Button, haptic: Boolean = false, onClick: () -> Unit) = composed {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val reduce = LocalReduceMotion.current
    val scale by animateFloatAsState(
        if (pressed && !reduce) Motion.pressScale else 1f,
        spring(dampingRatio = Motion.springDamping, stiffness = Motion.springStiff), label = "press",
    )
    val h = LocalHapticFeedback.current
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .combinedClickable(
            interactionSource = src, indication = null, role = role,
            onLongClick = onLongClick?.let { lc -> { h.performHapticFeedback(HapticFeedbackType.LongPress); lc() } },
            onClick = { if (haptic) h.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
        )
}

// ——————————————————— 波浪线 ———————————————————

@Composable
fun Squiggle(width: Dp, modifier: Modifier = Modifier, color: Color = LocalHatch.current.ink) {
    Canvas(modifier.size(width, Size.squiggleAmp * 2 + Size.stroke * 2)) {
        val amp = Size.squiggleAmp.toPx(); val wave = Size.squiggleWave.toPx()
        val p = Path(); val mid = size.height / 2
        var x = 0f; p.moveTo(0f, mid)
        while (x <= size.width) { p.lineTo(x, mid + amp * sin(2 * PI * x / wave).toFloat()); x += 1f }
        drawPath(p, color, style = Stroke(Size.stroke.toPx(), cap = StrokeCap.Round))
    }
}

// ——————————————————— 按钮 ———————————————————

@Composable
fun RoundKey(g: Glyph, desc: String, modifier: Modifier = Modifier, label: String? = null, onClick: () -> Unit) {
    val c = LocalHatch.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(Size.touch).semantics { contentDescription = desc }.press(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(Size.roundKey).clip(CircleShape).background(c.sticker).border(Size.stroke, c.ink, CircleShape),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(g) }
        }
        if (label != null) HText(label, Type.caps, color = c.secondary)
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, loading: Boolean = false, onClick: () -> Unit) {
    val c = LocalHatch.current
    Box(
        modifier.fillMaxWidth().height(Size.primaryButton).clip(Radius.full)
            .background(if (enabled) c.ink else c.faint)
            .then(if (enabled && !loading) Modifier.press(haptic = true, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) LoadingDots(color = c.onInk) else HText(text, Type.button, color = c.onInk)
    }
}

@Composable
fun TextLink(text: String, modifier: Modifier = Modifier, color: Color = LocalHatch.current.warmInk, onClick: () -> Unit) {
    var w by remember { mutableStateOf(0) }
    val d = LocalDensity.current
    Column(
        modifier.defaultMinSize(minHeight = Size.touch).press(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        HText(text, Type.aside.copy(fontSize = Type.tab.fontSize), color = color, modifier = Modifier.onSizeChanged { w = it.width })
        Spacer(Modifier.height(Space.xs))
        Squiggle(with(d) { w.toDp() }.coerceAtLeast(Size.tabSquiggle), color = color)
    }
}

@Composable
fun StatusPill(text: String, g: Glyph? = Glyph.Clock, modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Row(
        modifier.height(Size.pill).clip(Radius.full).background(c.green).padding(horizontal = Space.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (g != null) { GlyphIcon(g, tint = c.sticker, size = Size.pillGlyph); Spacer(Modifier.width(Space.s7)) }
        HText(text, Type.pill, color = c.sticker)
    }
}

@Composable
fun LiveLabel(text: String, modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(Size.statusDot).clip(CircleShape).background(c.green))
        Spacer(Modifier.width(Space.s7 - 1.dp))
        HText(text, Type.caps, color = c.green)
    }
}

// ——————————————————— 原子 ———————————————————

@Composable
fun ThinBar(progress: Float, label: String, modifier: Modifier = Modifier, pct: String? = null) {
    val c = LocalHatch.current
    val reduce = LocalReduceMotion.current
    val p by animateFloatAsState(progress.coerceIn(0f, 1f), if (reduce) tween(0) else tween(Motion.mediumMs), label = "bar")
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            HText(label, Type.caps, color = c.secondary, modifier = Modifier.weight(1f), maxLines = 1)
            HText(pct ?: "${(progress * 100).toInt()}%", Type.smallFigure)
        }
        Spacer(Modifier.height(Space.s7))
        Box(Modifier.fillMaxWidth().height(Size.bar).clip(Radius.full).background(c.hairline)) {
            Box(Modifier.fillMaxWidth(p).fillMaxHeight().clip(Radius.full).background(c.ink))
        }
    }
}

enum class Mark { Done, Due, Todo }

@Composable
fun CheckMarker(mark: Mark, modifier: Modifier = Modifier, size: Dp = Size.check) {
    val c = LocalHatch.current
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2 - Size.stroke.toPx() / 2
        when (mark) {
            Mark.Done -> drawCircle(c.ink, r + Size.stroke.toPx() / 2)
            Mark.Due -> { drawCircle(c.butter, r); drawCircle(c.ink, r, style = Stroke(Size.stroke.toPx())) }
            Mark.Todo -> { drawCircle(c.paper, r); drawCircle(c.ink, r, style = Stroke(Size.stroke.toPx())) }
        }
        if (mark == Mark.Done) {
            val s = this.size.minDimension
            val p = Path().apply { moveTo(s * 0.28f, s * 0.52f); lineTo(s * 0.44f, s * 0.68f); lineTo(s * 0.73f, s * 0.36f) }
            drawPath(p, c.paper, style = Stroke(Size.stroke.toPx() * 1.5f, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun Toggle(label: String, aside: String?, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    val c = LocalHatch.current
    Row(
        modifier.fillMaxWidth().defaultMinSize(minHeight = Size.touch).press(role = Role.Checkbox) { onChange(!checked) }
            .padding(vertical = Space.s10),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            HText(label, Type.rowTitle)
            if (aside != null) HText(aside, Type.aside.copy(fontSize = Type.smallFigure.fontSize), color = c.secondary)
        }
        Spacer(Modifier.width(Space.s12))
        CheckMarker(if (checked) Mark.Done else Mark.Todo)
    }
}

@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(Size.hairline).background(LocalHatch.current.hairline))
}

@Composable
fun SectionHead(title: String, caps: String? = null, modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Row(modifier.fillMaxWidth().padding(top = Space.s26, bottom = Space.s14), verticalAlignment = Alignment.Bottom) {
        HText(title, Type.section, modifier = Modifier.weight(1f))
        if (caps != null) HText(caps, Type.caps, color = c.secondary)
    }
}

@Composable
fun FigureStrip(figs: List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val c = LocalHatch.current
    Column(modifier.fillMaxWidth()) {
        Hairline()
        Row(Modifier.fillMaxWidth().padding(vertical = Space.s14), verticalAlignment = Alignment.CenterVertically) {
            figs.forEachIndexed { i, (v, l) ->
                if (i > 0) Box(Modifier.width(Size.hairline).height(Size.stripDivider).background(c.hairline))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    HText(v, Type.figure, maxLines = 1)
                    Spacer(Modifier.height(Space.xs))
                    HText(l, Type.caps, color = c.secondary, maxLines = 1)
                }
            }
        }
        Hairline()
    }
}

/** 文字页签：选中粗体墨色 + 波浪线（弹簧滑动），其余斜体灰。横向可滚，永不裁切。 */
@Composable
fun TextTabs(items: List<String>, selected: Int, modifier: Modifier = Modifier, edge: Dp = Space.margin, trailing: (@Composable () -> Unit)? = null, onSelect: (Int) -> Unit) {
    val c = LocalHatch.current
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(Space.s20)) {
            itemsIndexed(items) { i, t ->
                var w by remember { mutableStateOf(0) }
                val d = LocalDensity.current
                Column(
                    Modifier.defaultMinSize(minHeight = Size.touch).press(role = Role.Tab) { onSelect(i) },
                    verticalArrangement = Arrangement.Center,
                ) {
                    HText(t, if (i == selected) Type.tab else Type.tabIdle, color = if (i == selected) c.ink else c.secondary, modifier = Modifier.onSizeChanged { w = it.width }, maxLines = 1)
                    Spacer(Modifier.height(Space.xs + 1.dp))
                    if (i == selected) Squiggle(with(d) { w.toDp() }) else Spacer(Modifier.height(Size.squiggleAmp * 2 + Size.stroke * 2))
                }
            }
        }
        if (trailing != null) { trailing(); Spacer(Modifier.width(Space.s10)) }
    }
}

// ——————————————————— 容器 ———————————————————

@Composable
fun Sticker(modifier: Modifier = Modifier, tilt: Float = 0f, radius: Dp = Size.rHero, pad: Dp = Space.s16, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalHatch.current
    Column(
        modifier.rotate(tilt).warmShadow(radius).clip(androidx.compose.foundation.shape.RoundedCornerShape(radius))
            .background(c.sticker).border(Size.plateEdge, c.ink.copy(alpha = Size.stickerEdgeAlpha), androidx.compose.foundation.shape.RoundedCornerShape(radius))
            .padding(pad),
        content = content,
    )
}

@Composable
fun HatchSheet(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalHatch.current
    Column(
        modifier.fillMaxWidth().clip(Radius.sheet).background(c.sheet).border(Size.hairline, c.hairline, Radius.sheet).padding(horizontal = Space.s10),
        content = content,
    )
}

/** 输入框是一条线：小标签 + 衬线粗体值 + 墨线（空时为细线，占位斜体淡色）。 */
@Composable
fun LineField(
    label: String, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "", singleLine: Boolean = false, password: Boolean = false, keyboard: KeyboardType = KeyboardType.Text,
    style: TextStyle = Type.field,
) {
    val c = LocalHatch.current
    var focused by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(vertical = Space.s10)) {
        HText(label, Type.caps, color = c.secondary)
        Spacer(Modifier.height(Space.s7))
        Box {
            if (value.isEmpty()) HText(placeholder, Type.aside.copy(fontSize = style.fontSize), color = c.faint, maxLines = if (singleLine) 1 else 3)
            BasicTextField(
                value = value, onValueChange = onValue, singleLine = singleLine,
                textStyle = style.copy(color = c.ink),
                cursorBrush = SolidColor(c.ink),
                visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard),
                modifier = Modifier.fillMaxWidth().onFocusChangedCompat { focused = it },
            )
        }
        Spacer(Modifier.height(Space.s7))
        val active = focused || value.isNotEmpty()
        Box(Modifier.fillMaxWidth().height(if (active) Size.stroke else Size.hairline).background(if (active) c.ink else c.hairline))
    }
}

private fun Modifier.onFocusChangedCompat(f: (Boolean) -> Unit) = this.onFocusChanged { f(it.isFocused) }

@Composable
fun LoadingDots(modifier: Modifier = Modifier, color: Color = LocalHatch.current.ink) {
    val reduce = LocalReduceMotion.current
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "dots")
    val phase by t.animateFloat(0f, 3f, androidx.compose.animation.core.infiniteRepeatable(tween(900)), label = "p")
    Row(modifier.semantics { contentDescription = "加载中" }, horizontalArrangement = Arrangement.spacedBy(Space.xs + 2.dp)) {
        repeat(3) { i ->
            val a = if (reduce) 1f else if (phase.toInt() == i) 1f else 0.35f
            Box(Modifier.size(Size.statusDot).clip(CircleShape).background(color.copy(alpha = a)))
        }
    }
}

/** 便签：手写体（暂以衬线斜体兜底）+ 76dp 波浪线，右上角挂一支铅笔。用于空状态、用户笔记。 */
@Composable
fun NoteCard(label: String, text: String, modifier: Modifier = Modifier, pencil: Boolean = true, action: (@Composable () -> Unit)? = null) {
    val c = LocalHatch.current
    Box(modifier.fillMaxWidth()) {
        Sticker(Modifier.fillMaxWidth().padding(end = if (pencil) Space.s24 else 0.dp, top = Space.s10), tilt = Size.noteTilt, radius = Size.rNote, pad = Space.s18) {
            HText(label, Type.caps, color = c.secondary)
            Spacer(Modifier.height(Space.s10))
            HText(text, Type.hand)
            Spacer(Modifier.height(Space.s10))
            Squiggle(Size.noteSquiggle)
            if (action != null) { Spacer(Modifier.height(Space.s12)); action() }
        }
        if (pencil) Pencil(Modifier.align(Alignment.TopEnd).size(Size.pencilW, Size.pencilH).rotate(38f))
    }
}

@Composable
fun ErrorLine(text: String, modifier: Modifier = Modifier, actionLabel: String = "重试", retry: (() -> Unit)? = null) {
    val c = LocalHatch.current
    Row(modifier.fillMaxWidth().border(Size.stroke, c.error, Radius.note).padding(Space.s12), verticalAlignment = Alignment.CenterVertically) {
        HText(text, Type.aside, color = c.error, modifier = Modifier.weight(1f))
        if (retry != null) TextLink(actionLabel, color = c.error, onClick = retry)
    }
}
