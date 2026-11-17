package com.vathsa.tuner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.innerShadow
import androidx.compose.ui.draw.dropShadow
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.TextStyle
import kotlin.math.abs
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.vathsa.tuner.R
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

// Monochrome: a background, two greys for surfaces, two for text. No hue anywhere;
// state is shown with brightness and motion only.
val Bg = Color(0xFF0D0D0D)
val Surface1 = Color(0xFF161616)
val Surface2 = Color(0xFF222222)
val TextHi = Color(0xFFEAEAEA)
val TextLo = Color(0xFF7E7E7E)
val Track = Surface2

/**
 * TeX Gyre Heros: a free (GUST licence) Helvetica clone. Helvetica itself is licensed
 * and can't be bundled; if you have a licence, drop its files in res/font and swap here.
 */
val Heros = FontFamily(
    Font(R.font.heros_regular, FontWeight.Normal),
    Font(R.font.heros_bold, FontWeight.Bold),
)

private val Type = Typography().let { t ->
    fun TextStyle.h() = copy(fontFamily = Heros)
    t.copy(
        displayLarge = t.displayLarge.h(), displayMedium = t.displayMedium.h(), displaySmall = t.displaySmall.h(),
        headlineLarge = t.headlineLarge.h(), headlineMedium = t.headlineMedium.h(), headlineSmall = t.headlineSmall.h(),
        titleLarge = t.titleLarge.h(), titleMedium = t.titleMedium.h(), titleSmall = t.titleSmall.h(),
        bodyLarge = t.bodyLarge.h(), bodyMedium = t.bodyMedium.h(), bodySmall = t.bodySmall.h(),
        labelLarge = t.labelLarge.h(), labelMedium = t.labelMedium.h(), labelSmall = t.labelSmall.h(),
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

/** Same as the background; the inner shadows alone carry the inset effect. */
val InsetFill = Bg

/**
 * Neumorphic "inlaid" look: dark inner shadow from the top-left, faint highlight
 * from the bottom-right, as if the shape is carved into the background.
 */
fun Modifier.inset(shape: Shape): Modifier = this
    .clip(shape)
    .background(InsetFill, shape)
    .innerShadow(shape, Shadow(radius = 6.dp, color = Color.Black.copy(alpha = 0.75f), offset = DpOffset(3.dp, 3.dp)))
    .innerShadow(shape, Shadow(radius = 5.dp, color = Color.White.copy(alpha = 0.07f), offset = DpOffset((-2).dp, (-2).dp)))

private val Colors = darkColorScheme(
    primary = TextHi,
    background = Bg,
    surface = Bg,
    onBackground = TextHi,
    onSurface = TextHi,
)

/** Always dark: easier to read on a stage or in a dim room. */
@Composable
fun TunerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Type) {
        Box(Modifier.fillMaxSize().background(Bg)) { content() }
    }
}
