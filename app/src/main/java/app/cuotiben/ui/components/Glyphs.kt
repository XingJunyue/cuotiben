package app.cuotiben.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import app.cuotiben.ui.theme.LocalHatch
import app.cuotiben.ui.theme.Size

/** 本应用唯一的图标族：24 格网的圆头墨线字形，统一 1.5dp 线宽。 */
enum class Glyph { Add, Back, Close, More, Camera, Image, Export, Import, Sync, Trash, Edit, Ask, Spark, Clock, Check, Book, Cards, Calendar, Person, Chevron, Flag, Copy, Tag, Flame, Left, Right, Up, Down, Search, Filter, Rotate, Send, Crop }

@Composable
fun GlyphIcon(g: Glyph, modifier: Modifier = Modifier, tint: Color = LocalHatch.current.ink, size: Dp = Size.glyph) {
    Canvas(modifier.size(size)) { drawGlyph(g, tint, Size.stroke.toPx() * (this.size.minDimension / Size.glyph.toPx()).coerceIn(0.9f, 1.4f)) }
}

fun DrawScope.drawGlyph(g: Glyph, c: Color, sw: Float) {
    val u = size.minDimension / 24f
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(c, p(x1, y1), p(x2, y2), sw, StrokeCap.Round)
    fun path(b: Path.() -> Unit) = drawPath(Path().apply(b), c, style = st)
    fun Path.m(x: Float, y: Float) = moveTo(x * u, y * u)
    fun Path.l(x: Float, y: Float) = lineTo(x * u, y * u)
    fun Path.q(x1: Float, y1: Float, x: Float, y: Float) = quadraticBezierTo(x1 * u, y1 * u, x * u, y * u)
    fun rr(x: Float, y: Float, w: Float, h: Float, r: Float) =
        drawRoundRect(c, p(x, y), GSize(w * u, h * u), androidx.compose.ui.geometry.CornerRadius(r * u), style = st)
    fun circle(x: Float, y: Float, r: Float) = drawCircle(c, r * u, p(x, y), style = st)
    when (g) {
        Glyph.Add -> { line(12f, 5f, 12f, 19f); line(5f, 12f, 19f, 12f) }
        Glyph.Back, Glyph.Left -> path { m(15f, 5f); l(8f, 12f); l(15f, 19f) }
        Glyph.Right, Glyph.Chevron -> path { m(9f, 5f); l(16f, 12f); l(9f, 19f) }
        Glyph.Up -> path { m(5f, 15f); l(12f, 8f); l(19f, 15f) }
        Glyph.Down -> path { m(5f, 9f); l(12f, 16f); l(19f, 9f) }
        Glyph.Close -> { line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
        Glyph.More -> { listOf(6f, 12f, 18f).forEach { drawCircle(c, 1.4f * u, p(it, 12f)) } }
        Glyph.Camera -> { rr(3f, 7f, 18f, 13f, 2.5f); path { m(8f, 7f); l(9.5f, 4.5f); l(14.5f, 4.5f); l(16f, 7f) }; circle(12f, 13.5f, 3.6f) }
        Glyph.Image -> { rr(3.5f, 4.5f, 17f, 15f, 2f); path { m(4f, 17f); l(9f, 12f); l(13f, 16f); l(15.5f, 13.5f); l(20f, 18f) }; drawCircle(c, 1.6f * u, p(15.5f, 9f)) }
        Glyph.Export -> { line(12f, 3.5f, 12f, 14f); path { m(8f, 7.5f); l(12f, 3.5f); l(16f, 7.5f) }; path { m(5f, 12f); l(5f, 20f); l(19f, 20f); l(19f, 12f) } }
        Glyph.Import -> { line(12f, 3.5f, 12f, 14f); path { m(8f, 10f); l(12f, 14f); l(16f, 10f) }; path { m(5f, 12f); l(5f, 20f); l(19f, 20f); l(19f, 12f) } }
        Glyph.Sync -> {
            drawArc(c, -160f, 230f, false, p(5f, 5f), GSize(14f * u, 14f * u), style = st)
            path { m(16.5f, 3.5f); l(18.6f, 7.6f); l(14.2f, 8.2f) }
        }
        Glyph.Trash -> { line(4.5f, 6.5f, 19.5f, 6.5f); path { m(9f, 6.5f); l(9.5f, 4f); l(14.5f, 4f); l(15f, 6.5f) }; path { m(6.5f, 6.5f); l(7.5f, 20f); l(16.5f, 20f); l(17.5f, 6.5f) }; line(10.5f, 10f, 10.5f, 16.5f); line(13.5f, 10f, 13.5f, 16.5f) }
        Glyph.Edit -> { path { m(5f, 19f); l(5.6f, 15.4f); l(15.5f, 5.5f); l(18.5f, 8.5f); l(8.6f, 18.4f); close() }; line(13.5f, 7.5f, 16.5f, 10.5f) }
        Glyph.Ask -> { path { m(4f, 6f); q(4f, 4f, 6f, 4f); l(18f, 4f); q(20f, 4f, 20f, 6f); l(20f, 14f); q(20f, 16f, 18f, 16f); l(10f, 16f); l(6f, 20f); l(6f, 16f); q(4f, 16f, 4f, 14f); close() }; line(8.5f, 9f, 15.5f, 9f); line(8.5f, 12f, 13f, 12f) }
        Glyph.Spark -> { line(12f, 3f, 12f, 21f); line(3f, 12f, 21f, 12f); line(6f, 6f, 18f, 18f); line(18f, 6f, 6f, 18f) }
        Glyph.Clock -> { circle(12f, 12f, 8.5f); path { m(12f, 7.5f); l(12f, 12f); l(15f, 14f) } }
        Glyph.Check -> path { m(5f, 12.5f); l(10f, 17.5f); l(19f, 7f) }
        Glyph.Book -> { path { m(12f, 6.5f); q(8f, 4f, 3.5f, 5f); l(3.5f, 18.5f); q(8f, 17.5f, 12f, 20f); q(16f, 17.5f, 20.5f, 18.5f); l(20.5f, 5f); q(16f, 4f, 12f, 6.5f); close() }; line(12f, 6.5f, 12f, 20f) }
        Glyph.Cards -> { rr(7f, 3.5f, 12f, 15f, 2f); path { m(5f, 7f); l(5f, 19f); q(5f, 20.5f, 6.5f, 20.5f); l(15f, 20.5f) } }
        Glyph.Calendar -> { rr(3.5f, 5f, 17f, 15f, 2f); line(3.5f, 9.5f, 20.5f, 9.5f); line(8f, 3f, 8f, 6.5f); line(16f, 3f, 16f, 6.5f) }
        Glyph.Person -> { circle(12f, 8.5f, 4f); path { m(4.5f, 20f); q(5.5f, 13.5f, 12f, 13.5f); q(18.5f, 13.5f, 19.5f, 20f) } }
        Glyph.Flag -> { line(6f, 3.5f, 6f, 21f); path { m(6f, 4.5f); q(9f, 2.5f, 12f, 4.5f); q(15f, 6.5f, 18.5f, 4.5f); l(18.5f, 13f); q(15f, 15f, 12f, 13f); q(9f, 11f, 6f, 13f) } }
        Glyph.Copy -> { rr(8f, 8f, 12f, 12f, 2f); path { m(16f, 8f); l(16f, 5.5f); q(16f, 4f, 14.5f, 4f); l(5.5f, 4f); q(4f, 4f, 4f, 5.5f); l(4f, 14.5f); q(4f, 16f, 5.5f, 16f); l(8f, 16f) } }
        Glyph.Tag -> { path { m(4f, 4f); l(12f, 4f); l(20f, 12f); l(12f, 20f); l(4f, 12f); close() }; drawCircle(c, 1.5f * u, p(8.5f, 8.5f)) }
        Glyph.Search -> { circle(10.5f, 10.5f, 6f); line(15f, 15f, 20f, 20f) }
        Glyph.Filter -> { line(4f, 7f, 20f, 7f); line(7f, 12f, 17f, 12f); line(10f, 17f, 14f, 17f) }
        Glyph.Rotate -> {
            drawArc(c, -90f, 270f, false, p(5f, 6f), GSize(13f * u, 13f * u), style = st)
            path { m(9.5f, 3.5f); l(11.6f, 6.5f); l(8.4f, 8.4f) }
        }
        Glyph.Send -> { path { m(4f, 11.5f); l(20f, 4f); l(13.5f, 20f); l(11f, 13.5f); close() }; line(11f, 13.5f, 20f, 4f) }
        Glyph.Crop -> { path { m(7f, 3f); l(7f, 17f); l(21f, 17f) }; path { m(3f, 7f); l(17f, 7f); l(17f, 21f) } }
        Glyph.Flame -> path { m(12f, 21f); q(5f, 19f, 6f, 13f); q(7f, 9f, 10f, 7f); q(10f, 11f, 12.5f, 11.5f); q(11.5f, 6f, 15f, 3f); q(15f, 8f, 17.5f, 11f); q(20f, 15f, 17f, 18.5f); q(15f, 21f, 12f, 21f); close() }
    }
}

/** 实心填充版（徽章里的白色字形）。 */
fun DrawScope.fillGlyphBounds(): Rect = Rect(Offset.Zero, size)
