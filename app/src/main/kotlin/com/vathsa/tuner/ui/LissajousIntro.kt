package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Continues the system splash: draws the launcher's 3:2 Lissajous exactly where the splash
 * showed it, then drifts its phase φ through one full cycle — what an oscilloscope shows for a
 * fifth slightly out of tune — and settles back on the icon's pose before fading into the app.
 *
 * Curve: x = sin(3t + φ), y = sin(2t), t ∈ [0, 2π). The icon is φ = π/2, and shifting t by π
 * maps φ to φ + π with the same picture, so π is one full cycle of shapes.
 */
@Composable
fun LissajousIntro(onDone: () -> Unit) {
    val done by rememberUpdatedState(onDone)
    var phi by remember { mutableFloatStateOf((PI / 2).toFloat()) }
    var alpha by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(Unit) {
        val t0 = withFrameNanos { it }
        while (true) {
            val ms = (withFrameNanos { it } - t0) / 1e6
            val u = (ms / DRIFT_MS).coerceIn(0.0, 1.0)
            // Ease in and out, so it starts from and comes to rest on the icon.
            val eased = u * u * (3 - 2 * u)
            phi = (PI / 2 + PI * eased).toFloat()
            alpha = (1 - (ms - DRIFT_MS) / FADE_MS).coerceIn(0.0, 1.0).toFloat()
            if (ms >= DRIFT_MS + FADE_MS) break
        }
        done()
    }
    Canvas(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }.background(Bg)) {
        // The splash draws the 108-unit icon at 288 dp, centred in the window (measured on a
        // screen recording: the figure is 264 px wide at 2.625 px/dp); it spans ±18 units.
        val unit = ICON_SIZE.toPx() / 108f
        val amp = 18f * unit
        val path = Path()
        for (i in 0..POINTS) {
            val t = 2 * PI * i / POINTS
            val x = center.x + amp * sin(3 * t + phi).toFloat()
            val y = center.y + amp * sin(2 * t).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        // A blue glow under the trace, strongest mid-drift.
        val glow = sin((phi - PI / 2)).toFloat().coerceAtLeast(0f)
        if (glow > 0.01f) {
            drawPath(path, Blue.copy(alpha = 0.6f * glow), style = Stroke(width = 6f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        drawPath(path, TraceColor, style = Stroke(width = 2.2f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Same as the launcher icon. */
private val TraceColor = Color.White
private val ICON_SIZE = 288.dp
private const val POINTS = 360
private const val DRIFT_MS = 1100.0
private const val FADE_MS = 250.0
