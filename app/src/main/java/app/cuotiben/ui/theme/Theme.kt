package app.cuotiben.ui.theme

import android.provider.Settings
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit

/** 系统「关闭动画」时为 true：所有动效退化为瞬时。 */
val LocalReduceMotion = staticCompositionLocalOf { false }

@Composable
fun HatchTheme(dark: Boolean = false, content: @Composable () -> Unit) {
    val c = if (dark) DarkHatch else LightHatch
    val ctx = LocalContext.current
    val reduce = remember {
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    val scheme = if (dark) darkColorScheme(
        primary = c.ink, onPrimary = c.onInk, background = c.paper, onBackground = c.ink,
        surface = c.paper, onSurface = c.ink, surfaceVariant = c.sheet, onSurfaceVariant = c.secondary,
        outline = c.hairline, error = c.error, secondary = c.green,
    ) else lightColorScheme(
        primary = c.ink, onPrimary = c.onInk, background = c.paper, onBackground = c.ink,
        surface = c.paper, onSurface = c.ink, surfaceVariant = c.sheet, onSurfaceVariant = c.secondary,
        outline = c.hairline, error = c.error, secondary = c.green,
    )
    CompositionLocalProvider(
        LocalHatch provides c,
        LocalReduceMotion provides reduce,
        LocalTextSelectionColors provides TextSelectionColors(c.ink, c.butter),
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

private fun isCjk(ch: Char): Boolean {
    val b = Character.UnicodeBlock.of(ch)
    return b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
        b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
        b == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION ||
        b == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS ||
        b == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS ||
        b == Character.UnicodeBlock.HIRAGANA || b == Character.UnicodeBlock.KATAKANA
}

/**
 * 中西混排：拉丁字母与数字保持衬线（粗体/斜体），中文段改用系统 CJK 无衬线——
 * 标题 SemiBold、旁白 Regular（不伪斜体）、小标签 Medium + 0.5sp 字距。
 */
fun zhMixed(text: String, style: TextStyle): AnnotatedString {
    val italic = style.fontStyle == FontStyle.Italic
    val bold = (style.fontWeight ?: FontWeight.Normal) >= FontWeight.SemiBold
    val isLabel = style.fontFamily == Type.caps.fontFamily
    val zh = when {
        isLabel -> SpanStyle(fontFamily = Type.capsZh.fontFamily, fontWeight = Type.capsZh.fontWeight, letterSpacing = Type.capsZh.letterSpacing)
        italic -> SpanStyle(fontFamily = Type.asideZh.fontFamily, fontWeight = Type.asideZh.fontWeight, fontStyle = FontStyle.Normal)
        bold -> SpanStyle(fontFamily = Type.titleZh.fontFamily, fontWeight = Type.titleZh.fontWeight, letterSpacing = TextUnit.Unspecified)
        else -> SpanStyle(fontFamily = Type.asideZh.fontFamily, fontWeight = Type.asideZh.fontWeight)
    }
    return buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            val cjk = isCjk(text[i])
            var j = i
            while (j < text.length && isCjk(text[j]) == cjk) j++
            if (cjk) { pushStyle(zh); append(text.substring(i, j)); pop() } else append(text.substring(i, j))
            i = j
        }
    }
}
