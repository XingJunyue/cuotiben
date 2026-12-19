package app.cuotiben.ui.theme

// Butter Hatch design tokens — single source of truth, derived from /DESIGN.md.
// Never hard-code a hex, size or radius in a screen; read it from here.

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Immutable
data class HatchColors(
    val paper: Color, val sheet: Color, val sticker: Color, val hairline: Color,
    val ink: Color, val warmInk: Color, val secondary: Color, val faint: Color,
    val butter: Color, val green: Color, val error: Color, val onInk: Color,
    val plates: List<Color>, val plateDark: Color, val plateSubject: Color,
    val plateDarkSubject: Color = Color(0xFF554E43),
)

val LightHatch = HatchColors(
    paper = Color(0xFFF0EAD8), sheet = Color(0xFFF7F5EC), sticker = Color(0xFFFDFCF7),
    hairline = Color(0xFFD9D2BD), ink = Color(0xFF222322), warmInk = Color(0xFF38332C),
    secondary = Color(0xFF696457), faint = Color(0xFFABA38C),
    butter = Color(0xFFF8E098), green = Color(0xFF218871), error = Color(0xFFB4533C),
    onInk = Color(0xFFF0EAD8),
    plates = listOf(
        Color(0xFF97A59A), // sage
        Color(0xFFD3A48C), // clay
        Color(0xFF9DAAB4), // dusk
        Color(0xFFB7A0AB), // plum
        Color(0xFFE9D08A), // straw
        Color(0xFFAEAA82), // olive
    ),
    plateDark = Color(0xFF38332C), plateSubject = Color(0xFFF7F5EC),
)

val DarkHatch = LightHatch.copy(
    paper = Color(0xFF1E1C19), sheet = Color(0xFF262320), sticker = Color(0xFF2E2A26),
    hairline = Color(0xFF3A3630), ink = Color(0xFFEFE8D6), secondary = Color(0xFFA69F8E),
    faint = Color(0xFF6F6858), onInk = Color(0xFF1E1C19), plateSubject = Color(0xFF554E43),
)

object Space { // base 2dp
    val xs = 4.dp; val s7 = 7.dp; val s10 = 10.dp; val s12 = 12.dp; val s14 = 14.dp
    val s16 = 16.dp; val s18 = 18.dp; val s20 = 20.dp; val s24 = 24.dp; val s26 = 26.dp
    val none = 0.dp
    val margin = 20.dp; val coverMargin = 24.dp; val sheetMargin = 16.dp
}

object Radius {
    val dayPlate = RoundedCornerShape(5.dp); val rowPlate = RoundedCornerShape(6.dp)
    val plate = RoundedCornerShape(8.dp); val heroPlate = RoundedCornerShape(10.dp)
    val note = RoundedCornerShape(14.dp); val hero = RoundedCornerShape(18.dp)
    val sheet = RoundedCornerShape(20.dp); val full = RoundedCornerShape(percent = 50)
}

object Size {
    val primaryButton = 56.dp; val roundKey = 38.dp; val pill = 30.dp
    val hairline = 1.dp; val bar = 4.dp; val stroke = 1.5.dp
    val rowPlateW = 40.dp; val rowPlateH = 52.dp; val gridPlateW = 107.dp; val gridPlateH = 140.dp
    val heroPlateW = 92.dp; val heroPlateH = 122.dp
    const val plateAspect = 0.76f
    const val heroPlateTilt = -3f
    // —— 以下为 DESIGN.md 中其余组件尺寸（已按 393–412dp 宽的 0.9 系数换算显示级尺寸）——
    val touch = 48.dp                 // 最小触控区（Android 48dp）
    val avatar = 40.dp
    val fab = 56.dp
    val heroSticker = 146.dp
    val detailPlateW = 122.dp; val detailPlateH = 162.dp
    val dayPlateW = 33.dp; val dayPlateH = 42.dp; val calRow = 50.dp
    val ribbonW = 20.dp; val ribbonH = 38.dp; val ribbonInset = 22.dp; val ribbonRise = 8.dp
    /** 考前冲刺堆叠卡：后面每张错位露出的边、微倾角度、页码小圆点。 */
    val stackPeek = 7.dp; const val stackTiltA = 1.6f; const val stackTiltB = -1.2f; val pageDot = 6.dp
    val tabIcon = 20.dp; val tabBar = 64.dp; val tabSquiggle = 22.dp
    val squiggleAmp = 2.dp; val squiggleWave = 9.dp; val noteSquiggle = 76.dp
    val lineArt = 1.75.dp; val keyline = 0.9.dp; val tabWave = 1.4.dp; val plateEdge = 0.7.dp
    val gaugeW = 124.dp; val gaugeH = 62.dp; val gaugeStroke = 7.dp
    val gaugeSticker = 160.dp; val badge = 38.dp; val badgePill = 56.dp
    val statusDot = 7.dp; val check = 24.dp; val glyph = 16.dp
    val penBar = 8.dp; val penBarGap = 8.dp; val penChart = 96.dp
    val doodle = 62.dp; val sheetTitleZone = 118.dp
    val ratingKey = 64.dp
    val pillGlyph = 12.dp; val stripDivider = 36.dp; val pencilW = 46.dp; val pencilH = 56.dp
    val photoMax = 360.dp
    val rNote = 14.dp; val rHero = 18.dp; val rGauge = 20.dp; val rPlate = 8.dp; val rHeroPlate = 10.dp; val rRowPlate = 6.dp; val rDayPlate = 5.dp
    val plateInset = 6.dp
    val heroPlateCompactW = 84.dp; val heroPlateCompactH = 112.dp
    val thumbPx = 1280; val uploadPx = 2048
    const val stickerTiltA = -6f; const val stickerTiltB = 4f; const val noteTilt = -1.4f
    const val keylineAlpha = 0.55f; const val plateEdgeAlpha = 0.14f; const val stickerEdgeAlpha = 0.07f
    const val doodleTilt = -28f
}

object Motion { // 弹簧与时长；系统关闭动画时一律退化为瞬时
    const val springStiff = 500f; const val springDamping = 0.78f
    const val pressScale = 0.96f
    const val fastMs = 160; const val mediumMs = 280
}

// Latin/digits in serif; Chinese falls back to the system CJK sans (weight carries the voice).
private val Serif = FontFamily.Serif
private val Sans = FontFamily.SansSerif

object Type {
    val cover = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 52.sp, lineHeight = 52.sp, letterSpacing = (-1.1).sp)
    val sheetTitle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 46.sp, letterSpacing = (-0.9).sp)
    val detailTitle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 29.sp, letterSpacing = (-0.45).sp)
    val screenTitle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 22.sp)
    val section = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 20.sp)
    val figure = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 22.sp)
    val button = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    val rowTitle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    val tab = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    val tabIdle = TextStyle(fontFamily = Serif, fontStyle = FontStyle.Italic, fontSize = 15.sp)
    val itemTitle = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
    val aside = TextStyle(fontFamily = Serif, fontStyle = FontStyle.Italic, fontSize = 14.sp)
    val smallFigure = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    val caps = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 9.5.sp, letterSpacing = 0.13.em)
    val capsZh = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 10.sp, letterSpacing = 0.5.sp)
    val meta = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Medium, fontSize = 12.sp, fontFeatureSettings = "tnum")
    val pill = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
    val tabBar = TextStyle(fontFamily = Sans, fontSize = 10.5.sp)
    // Chinese voices
    val titleZh = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold)
    val asideZh = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal)
    val capsSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 8.5.sp, letterSpacing = 0.13.em)
    val gaugeFigure = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 24.sp)
    val hand = TextStyle(fontFamily = Serif, fontStyle = FontStyle.Italic, fontSize = 18.sp, lineHeight = 26.sp) // 手写体兜底
    val body = TextStyle(fontFamily = Serif, fontSize = 15.sp, lineHeight = 23.sp)
    val field = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 25.sp)
    val day = TextStyle(fontFamily = Serif, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    val serial = TextStyle(fontFamily = Serif, fontStyle = FontStyle.Italic, fontSize = 10.sp)
}

object Elevation { // warm shadows tinted #38332C
    val shadowTint = Color(0xFF38332C)
    const val plateAlpha = 0.16f; val plateY = 3.dp; val plateBlur = 5.dp
    const val stickerSoftAlpha = 0.06f
    const val stickerAlpha = 0.16f; val stickerY = 7.dp; val stickerBlur = 12.dp
}

val LocalHatch = staticCompositionLocalOf { LightHatch }
