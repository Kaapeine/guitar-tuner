package com.vathsa.tuner.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Where the app opens and every tool goes back to: the logo, moving, with a tool in each corner.
 */
@Composable
fun HomeScreen(
    /** Just after the system splash: the logo grows out of the icon it showed. */
    fromSplash: Boolean,
    onArrived: () -> Unit,
    onTuner: () -> Unit,
    onMetronome: () -> Unit,
    onPractice: () -> Unit,
    /** Null except in debug builds. */
    onFilm: (() -> Unit)?,
    onSettings: () -> Unit,
) {
    // 0 is the splash, 1 the finished screen.
    var arrived by remember { mutableFloatStateOf(if (fromSplash) 0f else 1f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (arrived < 1f) withFrameNanos { arrived = ((it - start) / 1e6f / ARRIVE_MS).coerceAtMost(1f) }
        onArrived()
    }
    Box(Modifier.fillMaxSize()) {
        // Centred in the whole window, as the splash's icon was, not in the safe area.
        MovingLogo({ arrived }, Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().safeDrawingPadding().graphicsLayer { alpha = arrived * arrived }) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Corner("Tuner", Alignment.TopStart, Modifier.weight(1f), onTuner) { tunerGlyph() }
                Corner("Metronome", Alignment.TopEnd, Modifier.weight(1f), onMetronome) { metronomeGlyph() }
            }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Corner("Practice", Alignment.BottomStart, Modifier.weight(1f), onPractice) { practiceGlyph() }
                if (onFilm != null) {
                    Corner("Film", Alignment.BottomEnd, Modifier.weight(1f), onFilm) { filmGlyph() }
                } else {
                    Box(Modifier.weight(1f))
                }
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = 16.dp).graphicsLayer { alpha = arrived * arrived }) {
            IconButton(onSettings, Modifier.align(Alignment.BottomCenter).semantics { contentDescription = "Settings" }) { GearIcon() }
        }
    }
}

@Composable
private fun Corner(label: String, corner: Alignment, modifier: Modifier, onClick: () -> Unit, glyph: DrawScope.() -> Unit) {
    val top = corner == Alignment.TopStart || corner == Alignment.TopEnd
    val start = corner == Alignment.TopStart || corner == Alignment.BottomStart
    Box(modifier.fillMaxHeight().padding(16.dp), contentAlignment = corner) {
        // Only the glyph and label take touches, with a small margin; the rest of the quarter does nothing.
        Column(
            Modifier.clip(CardShape).clickable(role = Role.Button, onClick = onClick).padding(8.dp),
            horizontalAlignment = if (start) Alignment.Start else Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The label is always the outer of the two.
            if (!top) Canvas(Modifier.size(28.dp), glyph)
            Text(label, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextHi, maxLines = 1)
            if (top) Canvas(Modifier.size(28.dp), glyph)
        }
    }
}

/**
 * The logo, the 3:2 Lissajous x = sin(3t + φ), y = sin(2t), with φ drifting: what an oscilloscope shows for
 * a fifth slightly out of tune. The icon is φ = π/2. Still if the phone's animations are off.
 */
@Composable
private fun MovingLogo(arrived: () -> Float, modifier: Modifier) {
    var phi by remember { mutableFloatStateOf((PI / 2).toFloat()) }
    LaunchedEffect(Unit) {
        if (!ValueAnimator.areAnimatorsEnabled()) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) withFrameNanos {
            val s = (it - start) / 1e9
            // Every 2π the figure repeats. Starts from rest, so it leaves the splash's pose gently.
            val turned = if (s < 1) s * s / 2 else s - 0.5
            phi = (PI / 2 + turned * 2 * PI / DRIFT_S).mod(2 * PI).toFloat()
        }
    }
    val path = remember { Path() }
    Canvas(modifier) {
        val a = arrived()
        val eased = a * a * (3 - 2 * a)
        // The splash draws the 108-unit icon at 288 dp (measured); the figure spans ±18 units, its line 2.2.
        val unit = 288.dp.toPx() / 108f
        val amp = 18f * unit * (1 + (GROWTH - 1) * eased)
        val line = 2.2f * unit
        path.rewind()
        for (i in 0..POINTS) {
            val t = 2 * PI * i / POINTS
            val x = center.x + amp * sin(3 * t + phi).toFloat()
            val y = center.y + amp * sin(2 * t).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        fun trace(width: Float, alpha: Float) =
            drawPath(path, Blue, alpha, Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        // A glow around the trace, which the icon doesn't have.
        trace(line * 5, 0.12f * eased)
        trace(line * 2.6f, 0.2f * eased)
        trace(line, 1f)
    }
}

private const val ARRIVE_MS = 900f
private const val GROWTH = 1.7f
private const val POINTS = 360

/** Seconds for the figure to go through all its shapes. */
private const val DRIFT_S = 16.0

// --- The corners' glyphs, drawn in a 28 dp square ---

private fun DrawScope.line() = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)

private fun DrawScope.strokeLine(x0: Float, y0: Float, x1: Float, y1: Float) =
    drawLine(TextLo, Offset(x0 * size.width, y0 * size.height), Offset(x1 * size.width, y1 * size.height), 1.75.dp.toPx(), StrokeCap.Round)

/** A dial with its needle. */
private fun DrawScope.tunerGlyph() {
    val r = size.width * 0.46f
    drawArc(TextLo, 200f, 140f, false, Offset(center.x - r, size.height * 0.22f), Size(r * 2, r * 2), style = line())
    strokeLine(0.5f, 0.78f, 0.62f, 0.38f)
}

/** A pendulum and its weight. */
private fun DrawScope.metronomeGlyph() {
    drawPath(
        Path().apply {
            moveTo(size.width * 0.36f, size.height * 0.08f)
            lineTo(size.width * 0.64f, size.height * 0.08f)
            lineTo(size.width * 0.84f, size.height * 0.92f)
            lineTo(size.width * 0.16f, size.height * 0.92f)
            close()
        },
        TextLo,
        style = line(),
    )
    strokeLine(0.5f, 0.7f, 0.74f, 0.2f)
}

/** A waveform. */
private fun DrawScope.practiceGlyph() {
    for ((i, h) in listOf(0.16f, 0.5f, 0.84f, 0.4f, 0.64f, 0.2f).withIndex()) {
        val x = 0.08f + i * 0.168f
        strokeLine(x, 0.5f - h / 2, x, 0.5f + h / 2)
    }
}

/** A camera. */
private fun DrawScope.filmGlyph() {
    drawRoundRect(
        TextLo,
        Offset(size.width * 0.05f, size.height * 0.24f),
        Size(size.width * 0.6f, size.height * 0.52f),
        androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()),
        style = line(),
    )
    drawPath(
        Path().apply {
            moveTo(size.width * 0.65f, size.height * 0.46f)
            lineTo(size.width * 0.95f, size.height * 0.28f)
            lineTo(size.width * 0.95f, size.height * 0.72f)
            lineTo(size.width * 0.65f, size.height * 0.54f)
        },
        TextLo,
        style = line(),
    )
}
