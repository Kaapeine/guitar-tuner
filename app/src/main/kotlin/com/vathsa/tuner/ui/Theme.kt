package com.vathsa.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.vathsa.tuner.R
import kotlin.math.abs

// The Flow Field design system (https://vthsa.in/design): black, one monospace font, one electric
// blue, thin borders. Things are separated by space or a border, never by fills, shadows or
// gradients. Blue is for highlights; text to be read is white, or grey-blue if it's secondary.
// The tuner's red-to-green is the one exception, inside its own display (see [tuneColor]).

/** --ff-bg */
val Bg = Color(0xFF000000)
/** --ff-text */
val TextHi = Color(0xFFFFFFFF)
/** --ff-muted */
val TextLo = Color(0xFF7D91BE)
/** --ff-accent */
val Blue = Color(0xFF2337FF)
/** --ff-accent-dark: borders of menus and sheets, and a filled button while pressed. */
val BlueDark = Color(0xFF000D8A)
/** --ff-line: cards and dividers. */
val Line = Color.White.copy(alpha = 0.1f)
/** --ff-line-strong: buttons and other controls at rest. */
val LineStrong = Color.White.copy(alpha = 0.2f)
/** The faint fill of an ordinary button (.ff-btn). */
val ButtonFill = Color.White.copy(alpha = 0.06f)

val MenuShape = RoundedCornerShape(6.dp)
val CardShape = RoundedCornerShape(8.dp)
val PanelShape = RoundedCornerShape(10.dp)
val PillShape = RoundedCornerShape(50)

/** Space Mono (SIL Open Font License), for everything. */
val SpaceMono = FontFamily(
    Font(R.font.space_mono_regular, FontWeight.Normal),
    Font(R.font.space_mono_bold, FontWeight.Bold),
    Font(R.font.space_mono_italic, FontWeight.Normal, FontStyle.Italic),
)

private val Type = Typography().let { t ->
    fun TextStyle.m() = copy(fontFamily = SpaceMono, letterSpacing = TextStyle.Default.letterSpacing)
    t.copy(
        displayLarge = t.displayLarge.m(), displayMedium = t.displayMedium.m(), displaySmall = t.displaySmall.m(),
        headlineLarge = t.headlineLarge.m(), headlineMedium = t.headlineMedium.m(), headlineSmall = t.headlineSmall.m(),
        titleLarge = t.titleLarge.m(), titleMedium = t.titleMedium.m(), titleSmall = t.titleSmall.m(),
        bodyLarge = t.bodyLarge.m().copy(lineHeight = 1.5.em), // the default for every Text
        bodyMedium = t.bodyMedium.m(), bodySmall = t.bodySmall.m(),
        labelLarge = t.labelLarge.m(), labelMedium = t.labelMedium.m(), labelSmall = t.labelSmall.m(),
    )
}

/** Within this many cents: fully green, and the arc locks green. */
const val TUNE_GREEN_CENTS = 5.0
/** This far off or more: fully red. */
const val TUNE_RED_CENTS = 30.0

/**
 * Green when in tune, red when far off, sweeping the hue through amber in between
 * (a straight RGB blend of red and green would go muddy brown in the middle).
 */
fun tuneColor(cents: Double): Color {
    val t = ((abs(cents) - TUNE_GREEN_CENTS) / (TUNE_RED_CENTS - TUNE_GREEN_CENTS)).coerceIn(0.0, 1.0).toFloat()
    return Color.hsv(hue = 140f * (1f - t), saturation = 0.6f, value = 0.9f)
}

/** A black box with a thin border: cards, menus, messages. */
fun Modifier.bordered(shape: Shape, color: Color = Line): Modifier =
    clip(shape).background(Bg).border(1.dp, color, shape)

/** The 2 px blue underline that marks the current item. */
fun Modifier.blueUnderline(show: Boolean = true): Modifier = if (!show) this else drawBehind {
    val w = 2.dp.toPx()
    val y = size.height + w
    drawLine(Blue, Offset(0f, y), Offset(size.width, y), w)
}

private val Colors = darkColorScheme(
    primary = Blue,
    onPrimary = TextHi,
    background = Bg,
    onBackground = TextHi,
    surface = Bg,
    onSurface = TextHi,
    onSurfaceVariant = TextLo,
    surfaceContainerLowest = Bg,
    surfaceContainerLow = Bg,
    surfaceContainer = Bg,
    surfaceContainerHigh = Bg,
    surfaceContainerHighest = Bg,
    surfaceTint = Color.Transparent,
    outline = LineStrong,
    outlineVariant = Line,
)

/** Always black: the design has no light version, and it's easier to read on a stage. */
@Composable
fun TunerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type) {
        Box(Modifier.fillMaxSize().background(Bg)) { content() }
    }
}
