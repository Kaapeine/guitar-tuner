package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.dsp.tempoName
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pendulum geometry, in the 300 × 480 units of the original vthsa.in toy. Only the window
 * [VX]..[VX]+[VW] × [VY]..[VY]+[VH] is drawn: the scale, rod and pivot, without the case.
 */
object PendulumGeometry {
    const val PIVOT_X = 150f
    /** Just below the slot (the original case hid 85 units of rod under a panel). */
    const val PIVOT_Y = 372f
    /** The stopper at the top of the rod, and the slot the scale is printed beside. */
    const val STOPPER_Y = 38f
    /** About a beat lamp's size on screen: the lamp circle is the app's repeated motif. */
    const val STOPPER_R = 8f
    const val SLOT_TOP = 48f
    const val SLOT_BOTTOM = 343f
    /** Half the weight's height. */
    const val WEIGHT_HALF = 12f
    /**
     * Weight centre at [SCALE_MIN] and [SCALE_MAX] BPM: slowest, it rests against the
     * stopper; fastest, its bottom edge lines up with the bottom of the slot.
     */
    const val Y_SLOW = STOPPER_Y + STOPPER_R + WEIGHT_HALF
    const val Y_FAST = SLOT_BOTTOM - WEIGHT_HALF
    const val SCALE_MIN = 40
    const val SCALE_MAX = 208
    /** Swing amplitude, degrees each side. */
    const val SWING = 6f

    /** The drawn window. */
    const val VX = 70f
    const val VY = 26f
    const val VW = 160f
    const val VH = PIVOT_Y + 8f - VY

    /** Maelzel's tempo marks, the numbers printed on mechanical metronomes. */
    val MARKS = listOf(
        40, 42, 44, 46, 48, 50, 52, 54, 56, 58, 60, 63, 66, 69, 72, 76, 80, 84, 88, 92, 96, 100,
        104, 108, 112, 116, 120, 126, 132, 138, 144, 152, 160, 168, 176, 184, 192, 200, 208,
    )

    fun weightY(bpm: Double) =
        (Y_SLOW + (bpm.toFloat() - SCALE_MIN) / (SCALE_MAX - SCALE_MIN) * (Y_FAST - Y_SLOW)).coerceIn(Y_SLOW, Y_FAST)

    fun bpmAt(y: Float): Int {
        val t = ((y - Y_SLOW) / (Y_FAST - Y_SLOW)).coerceIn(0f, 1f)
        return (SCALE_MIN + t * (SCALE_MAX - SCALE_MIN)).roundToInt()
    }

    /** Rod angle (degrees, clockwise) pointing from the pivot to (x, y). */
    fun angleTo(x: Float, y: Float) =
        Math.toDegrees(atan2((x - PIVOT_X).toDouble(), (PIVOT_Y - y).toDouble())).toFloat().coerceIn(-SWING, SWING)

    /** Rotate (x, y) by [deg] around the pivot. */
    fun rotate(x: Float, y: Float, deg: Float): Offset {
        val r = Math.toRadians(deg.toDouble())
        val dx = x - PIVOT_X
        val dy = y - PIVOT_Y
        return Offset(
            (PIVOT_X + dx * cos(r) - dy * sin(r)).toFloat(),
            (PIVOT_Y + dx * sin(r) + dy * cos(r)).toFloat(),
        )
    }
}

private val Rod = Color(0xFF6E6E6E)
private val WeightFill = Color(0xFFD6D6D6)
private const val SLOT_W = 72f
private const val SLOT_LEFT = 150f - SLOT_W / 2

/**
 * The pendulum on its tempo scale, flat. [angle] is read only inside a graphics layer, so
 * swinging never recomposes or repaints the scale; [bpm] moves the weight, whose index line
 * points at the tempo on the scale.
 */
@Composable
fun PendulumDevice(bpm: Double, angle: () -> Float, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    Box(modifier.aspectRatio(PendulumGeometry.VW / PendulumGeometry.VH)) {
        // Scale: drawn once per size.
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val labels = scaleLabels(measurer, this)
                onDrawBehind {
                    scale(size.width / PendulumGeometry.VW, pivot = Offset.Zero) {
                        translate(-PendulumGeometry.VX, -PendulumGeometry.VY) {
                            drawRoundRect(
                                Surface2,
                                Offset(SLOT_LEFT, PendulumGeometry.SLOT_TOP),
                                Size(SLOT_W, PendulumGeometry.SLOT_BOTTOM - PendulumGeometry.SLOT_TOP),
                                CornerRadius(6f),
                                style = Stroke(1f),
                            )
                            labels(this)
                            drawCircle(TextLo, 5f, Offset(PendulumGeometry.PIVOT_X, PendulumGeometry.PIVOT_Y))
                        }
                    }
                }
            },
        )
        // Rod and weight, rotated around the pivot by the GPU.
        Canvas(
            Modifier.fillMaxSize().graphicsLayer {
                rotationZ = angle()
                transformOrigin = TransformOrigin(
                    (PendulumGeometry.PIVOT_X - PendulumGeometry.VX) / PendulumGeometry.VW,
                    (PendulumGeometry.PIVOT_Y - PendulumGeometry.VY) / PendulumGeometry.VH,
                )
            },
        ) {
            val s = size.width / PendulumGeometry.VW
            // Lamp outline width, in viewbox units.
            val line = 1.75.dp.toPx() / s
            scale(s, pivot = Offset.Zero) {
                translate(-PendulumGeometry.VX, -PendulumGeometry.VY) {
                    rodAndWeight(bpm, line)
                }
            }
        }
    }
}

private fun DrawScope.rodAndWeight(bpm: Double, line: Float) {
    val stopper = Offset(150f, PendulumGeometry.STOPPER_Y)
    drawLine(Rod, Offset(150f, stopper.y + PendulumGeometry.STOPPER_R), Offset(150f, PendulumGeometry.PIVOT_Y), 2.5f)
    // The stopper is drawn like a beat lamp (outline), the app's repeated circle.
    drawCircle(TextHi, PendulumGeometry.STOPPER_R, stopper, style = Stroke(line))
    val h = PendulumGeometry.WEIGHT_HALF
    translate(150f, PendulumGeometry.weightY(bpm)) {
        val bob = Path().apply {
            moveTo(-24f, -h); lineTo(24f, -h); lineTo(19f, h); lineTo(-19f, h); close()
        }
        drawPath(bob, WeightFill)
        // Index line across the middle: the tempo is where it meets the scale.
        drawLine(Bg, Offset(-21.5f, 0f), Offset(21.5f, 0f), 1.5f)
    }
}

/**
 * A text style sized in viewbox units: text is measured in px and then drawn inside the
 * viewbox scale, so a size of [units] px comes out [units] viewbox units tall.
 */
private fun unitStyle(density: Density, units: Float, color: Color, weight: FontWeight = FontWeight.Normal, italic: Boolean = false) =
    TextStyle(
        fontFamily = Heros,
        fontSize = (units / (density.density * density.fontScale)).sp,
        fontWeight = weight,
        fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
        color = color,
    )

/** Tick marks and Maelzel numbers alternating either side of the slot, and tempo names in it. */
private fun scaleLabels(measurer: TextMeasurer, density: Density): DrawScope.() -> Unit {
    // Same-side marks are only 6.5 units apart at the slow end (40, 44, 48…).
    val num = unitStyle(density, 7f, TextLo)
    val zone = unitStyle(density, 8.5f, TextLo.copy(alpha = 0.7f), italic = true)
    val tick = TextLo.copy(alpha = 0.6f)
    val numbers = PendulumGeometry.MARKS.mapIndexed { i, bpm ->
        Triple(i % 2 == 0, PendulumGeometry.weightY(bpm.toDouble()), measurer.measure("$bpm", num))
    }
    val zones = listOf(50, 71, 92, 114, 144, 184).map { bpm ->
        PendulumGeometry.weightY(bpm.toDouble()) to measurer.measure(tempoName(bpm.toDouble()), zone)
    }
    return {
        for ((left, y, text) in numbers) {
            // Ticks run 12 units out from the slot, numbers 3 units beyond.
            val (x1, x2) = if (left) SLOT_LEFT - 14f to SLOT_LEFT - 2f else SLOT_LEFT + SLOT_W + 2f to SLOT_LEFT + SLOT_W + 14f
            drawLine(tick, Offset(x1, y), Offset(x2, y), 1f)
            val tx = if (left) x1 - 3f - text.size.width else x2 + 3f
            drawText(text, topLeft = Offset(tx, y - text.size.height / 2f))
        }
        for ((y, text) in zones) {
            drawText(text, topLeft = Offset(150f - text.size.width / 2f, y - text.size.height / 2f))
        }
    }
}

/** For hit testing (viewbox units): is (x, y) on the weight, with the rod at [angle]? */
fun onWeight(x: Float, y: Float, bpm: Double, angle: Float): Boolean {
    val c = PendulumGeometry.rotate(PendulumGeometry.PIVOT_X, PendulumGeometry.weightY(bpm), angle)
    // A little bigger than the 48 × 24 weight, for fingers.
    return kotlin.math.abs(x - c.x) < 32f && kotlin.math.abs(y - c.y) < 22f
}

/** Is (x, y) on the rod (within a finger's width), with the rod at [angle]? */
fun onRod(x: Float, y: Float, angle: Float): Boolean {
    if (y < 25f || y > PendulumGeometry.PIVOT_Y) return false
    // Undo the rotation, then the rod is the vertical line x = 150.
    val p = PendulumGeometry.rotate(x, y, -angle)
    return kotlin.math.abs(p.x - PendulumGeometry.PIVOT_X) < 24f
}
