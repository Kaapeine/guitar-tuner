package com.vathsa.tuner.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

const val ARC_RANGE_CENTS = 50f
/** Half the arc's sweep: ±50 ¢ maps to ±55° either side of 12 o'clock. */
private const val HALF_SWEEP_DEG = 55f
private const val DEG_PER_CENT = HALF_SWEEP_DEG / ARC_RANGE_CENTS

/**
 * Ableton-style classic tuner: a ball travels along a shallow curve, and a circle
 * outline at the top marks the target. In tune = the ball sits inside the circle.
 */
@Composable
fun TunerArc(cents: Double?, locked: Boolean, ballColor: Color, modifier: Modifier = Modifier) {
    val target = cents?.toFloat()?.coerceIn(-ARC_RANGE_CENTS, ARC_RANGE_CENTS) ?: 0f
    val animCents by animateFloatAsState(
        target,
        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow),
        label = "cents",
    )
    val ballAlpha by animateFloatAsState(if (cents == null) 0f else 1f, tween(250), label = "ball")
    val lockAmount by animateFloatAsState(if (locked) 1f else 0f, tween(300), label = "lock")
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "pulse",
    )

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontFamily = SpaceMono, fontSize = 12.sp, color = TextLo)

    Canvas(modifier.fillMaxWidth().aspectRatio(2.6f)) {
        val w = size.width
        val line = w * 0.006f
        val targetR = w * 0.045f
        // Same size as the target: in tune, the ball exactly fills the circle.
        val ballR = targetR

        // Circle whose top edge is the curve; chord spans ~90% of the width.
        val radius = w * 0.55f
        val center = Offset(w / 2f, targetR * 1.6f + radius)

        fun pointAt(c: Float): Offset {
            val a = Math.toRadians((-90f + c * DEG_PER_CENT).toDouble())
            return Offset(center.x + radius * cos(a).toFloat(), center.y + radius * sin(a).toFloat())
        }

        // In tune: the curve and the target turn the tuned green.
        val tuned = tuneColor(0.0)

        // The curve.
        drawArc(
            lerp(LineStrong, tuned, lockAmount), -90f - HALF_SWEEP_DEG, 2 * HALF_SWEEP_DEG, false,
            Offset(center.x - radius, center.y - radius), Size(radius * 2, radius * 2),
            style = Stroke(line, cap = StrokeCap.Round),
        )

        // Small ticks every 10 ¢, slightly longer at ±50.
        for (c in -50..50 step 10) {
            if (c == 0) continue
            val a = Math.toRadians((-90f + c * DEG_PER_CENT).toDouble())
            val len = if (c % 50 == 0) line * 4f else line * 2.5f
            val r0 = radius + line * 2f
            drawLine(
                TextLo.copy(alpha = 0.5f),
                Offset(center.x + r0 * cos(a).toFloat(), center.y + r0 * sin(a).toFloat()),
                Offset(center.x + (r0 + len) * cos(a).toFloat(), center.y + (r0 + len) * sin(a).toFloat()),
                strokeWidth = line * 0.8f,
                cap = StrokeCap.Round,
            )
        }

        // Range labels just inside each end of the curve.
        for (c in listOf(-50, 50)) {
            val a = Math.toRadians((-90f + c * DEG_PER_CENT).toDouble())
            val r = radius - line * 9f
            val layout = textMeasurer.measure(if (c < 0) "−50" else "+50", labelStyle)
            drawText(
                layout,
                topLeft = Offset(
                    center.x + r * cos(a).toFloat() - layout.size.width / 2f,
                    center.y + r * sin(a).toFloat() - layout.size.height / 2f,
                ),
            )
        }

        // Target outline at 0 ¢, with a soft halo when locked.
        val top = pointAt(0f)
        drawCircle(Bg, targetR, top) // hide the curve behind the target
        if (lockAmount > 0f) {
            drawCircle(tuned, targetR * (1.25f + 0.15f * pulse), top, alpha = lockAmount * (0.08f + 0.08f * pulse))
        }
        drawCircle(
            lerp(TextLo, tuned, lockAmount), targetR, top,
            style = Stroke(line * (1f + 0.5f * lockAmount)),
        )

        // The ball.
        if (ballAlpha > 0f) drawCircle(ballColor, ballR, pointAt(animCents), alpha = ballAlpha)
    }
}

/** Small direction arrow beside the note name; [lit] when you should tune that way. */
@Composable
fun TuneArrow(pointsRight: Boolean, lit: Boolean, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    val alpha by animateFloatAsState(if (lit) 1f else 0.18f, tween(150), label = "arrow")
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            if (pointsRight) {
                moveTo(w * 0.2f, 0f); lineTo(w, h / 2f); lineTo(w * 0.2f, h)
            } else {
                moveTo(w * 0.8f, 0f); lineTo(0f, h / 2f); lineTo(w * 0.8f, h)
            }
            close()
        }
        drawPath(p, if (lit) TextHi else TextLo, alpha = alpha)
    }
}

private fun lerp(a: Color, b: Color, t: Float) = androidx.compose.ui.graphics.lerp(a, b, t)
