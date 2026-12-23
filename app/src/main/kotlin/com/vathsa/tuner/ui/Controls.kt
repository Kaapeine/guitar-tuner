package com.vathsa.tuner.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.vathsa.tuner.dsp.Accent

/**
 * The design's button: a thin border over a faint fill, which turns blue while held or while
 * [latched] (a mode that's on). [primary] fills it with blue: one per screen, for the main action.
 * Disabled buttons fade as a whole, so their content needn't.
 */
@Composable
fun OutlineButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    latched: Boolean = false,
    primary: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val down by interaction.collectIsPressedAsState()
    val fill by animateColorAsState(if (!primary) ButtonFill else if (down) BlueDark else Blue, tween(150), label = "fill")
    val border by animateColorAsState(
        if (primary) fill else if (down || latched) Blue else LineStrong, tween(150), label = "border",
    )
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(fill)
            .border(if (latched && !primary) 2.dp else 1.dp, border, shape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/** Small dot on a key: blue when what it controls is on. */
@Composable
fun Lamp(on: Boolean, size: Dp = 6.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(if (on) Blue else LineStrong))
}

/**
 * Beat lamps, drawn like the tuner's target: an outline circle that fills when that beat is
 * heard. Accent: big, brighter outline. Normal: small. Mute: faint outline. Tap one to cycle
 * accent → normal → mute. Lamps shrink to fit long bars (up to 12 beats).
 */
@Composable
fun BeatLeds(pattern: List<Accent>, lit: Int?, onCycle: (Int) -> Unit) {
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val cell = min(44.dp, maxWidth / pattern.size)
        Row(verticalAlignment = Alignment.CenterVertically) {
            for ((i, accent) in pattern.withIndex()) {
                val on = lit == i
                Canvas(Modifier.size(cell).clip(CircleShape).clickable { onCycle(i) }) {
                    val r = size.minDimension / 2 * if (accent == Accent.Loud) 0.72f else 0.5f
                    val line = 1.75.dp.toPx()
                    when {
                        on && accent != Accent.Mute -> drawCircle(TextHi, r)
                        on -> drawCircle(TextLo, r, style = Stroke(line))
                        else -> drawCircle(
                            when (accent) {
                                Accent.Loud -> TextHi
                                Accent.Normal -> TextLo
                                Accent.Mute -> TextLo.copy(alpha = 0.3f)
                            },
                            r,
                            style = Stroke(line),
                        )
                    }
                }
            }
        }
    }
}

/** − and + drawn as strokes, so they sit exactly centred (text glyphs ride on the baseline). */
@Composable
fun MinusIcon(modifier: Modifier = Modifier, color: Color = TextHi) {
    Canvas(modifier) {
        val w = 2.dp.toPx()
        drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), w, StrokeCap.Round)
    }
}

@Composable
fun PlusIcon(modifier: Modifier = Modifier, color: Color = TextHi) {
    Canvas(modifier) {
        val w = 2.dp.toPx()
        drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), w, StrokeCap.Round)
        drawLine(color, Offset(center.x, 0f), Offset(center.x, size.height), w, StrokeCap.Round)
    }
}

@Composable
fun PlayPauseGlyph(playing: Boolean, color: Color, modifier: Modifier = Modifier.size(18.dp)) {
    Canvas(modifier) {
        if (playing) {
            val w = size.width * 0.3f
            drawRect(color, topLeft = Offset(size.width * 0.1f, 0f), size = Size(w, size.height))
            drawRect(color, topLeft = Offset(size.width * 0.6f, 0f), size = Size(w, size.height))
        } else {
            drawPath(
                Path().apply {
                    // Vertices at x = ¼, 1, ¼: the centroid is at ½, so it looks centred.
                    moveTo(size.width * 0.25f, 0f)
                    lineTo(size.width, size.height / 2)
                    lineTo(size.width * 0.25f, size.height)
                    close()
                },
                color,
            )
        }
    }
}
