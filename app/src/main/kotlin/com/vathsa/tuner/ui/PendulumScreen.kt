package com.vathsa.tuner.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.pow

/** The rod's angle when the clock isn't driving it (dragged, or easing back to rest). */
@Stable
class PendulumState {
    var restAngle by mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)

    /**
     * Beat phase for letting go at the current [restAngle]: it swings toward the centre and on
     * to the far end, where the first click sounds. From the right, phase 0..0.5; from the
     * left, 1..1.5 (angle = SWING·cos(π·phase)).
     */
    fun releasePhase(): Double {
        val n = (restAngle / PendulumGeometry.SWING).toDouble().coerceIn(-1.0, 1.0)
        val p = acos(n) / PI
        return if (n < 0) 2 - p else p
    }
}

@Composable
fun rememberPendulumState() = remember { PendulumState() }

/**
 * The pendulum in place of the dial: drag the weight to set the tempo, flick the rod to
 * start, tap it while playing to stop.
 */
@Composable
fun PendulumFace(
    state: PendulumState,
    bpm: Double,
    playing: Boolean,
    clock: MetronomeClock,
    onBpm: (Int) -> Unit,
    /** Start from [PendulumState.releasePhase]. */
    onRelease: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPlaying by rememberUpdatedState(playing)
    val currentBpm by rememberUpdatedState(bpm)
    val release by rememberUpdatedState(onRelease)
    val view = LocalView.current
    /** Tempo from a weight drag, with a thunk when the weight reaches either end of its travel. */
    var lastDragBpm = 0
    fun dragTo(y: Float) {
        val b = PendulumGeometry.bpmAt(y)
        val atEnd = b == PendulumGeometry.SCALE_MIN || b == PendulumGeometry.SCALE_MAX
        if (atEnd && b != lastDragBpm) {
            view.performHapticFeedback(
                if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                else HapticFeedbackConstants.LONG_PRESS,
            )
        }
        lastDragBpm = b
        onBpm(b)
    }
    // Swing: angle = SWING·cos(π·phase), so beats (whole numbers) fall on the ends.
    val angle = {
        if (playing && !state.dragging) (PendulumGeometry.SWING * cos(PI * clock.phase)).toFloat() else state.restAngle
    }

    LaunchedEffect(playing) {
        if (playing) {
            // Track the live swing every frame, so the moment it stops the rod is already
            // where it was (otherwise the first stopped frame shows a stale angle and the rod
            // flashes to the other end).
            while (true) {
                withFrameNanos { }
                if (!state.dragging) state.restAngle = (PendulumGeometry.SWING * cos(PI * clock.phase)).toFloat()
            }
        }
        // Just stopped: ease from where it is back to rest over 450 ms (ease-out cubic),
        // as on vthsa.in, unless it's grabbed.
        val from = state.restAngle
        val t0 = withFrameNanos { it }
        while (!state.dragging) {
            val t = ((withFrameNanos { it } - t0) / 450e6).coerceAtMost(1.0)
            state.restAngle = (from * (1 - t).pow(3)).toFloat()
            if (t >= 1.0) break
        }
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PendulumDevice(
            bpm = bpm,
            angle = angle,
            modifier = Modifier.weight(1f).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // Touch position in viewbox units.
                    val k = PendulumGeometry.VW / size.width
                    fun vx(px: Float) = px * k + PendulumGeometry.VX
                    fun vy(py: Float) = py * k + PendulumGeometry.VY
                    val x = vx(down.position.x)
                    val y = vy(down.position.y)
                    val a = angle()
                    val mode = when {
                        onWeight(x, y, currentBpm, a) -> "tempo"
                        isPlaying -> "stop"
                        onRod(x, y, a) -> "swing"
                        else -> return@awaitEachGesture
                    }
                    down.consume()
                    when (mode) {
                        "stop" -> { onStop(); return@awaitEachGesture }
                        "tempo" -> { lastDragBpm = currentBpm.roundToInt(); dragTo(y) }
                        "swing" -> { state.dragging = true; state.restAngle = PendulumGeometry.angleTo(x, y) }
                    }
                    while (true) {
                        val event = awaitPointerEvent()
                        val c = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        if (mode == "tempo") dragTo(vy(c.position.y))
                        else state.restAngle = PendulumGeometry.angleTo(vx(c.position.x), vy(c.position.y))
                    }
                    if (mode == "swing") {
                        release()
                        state.dragging = false
                    }
                }
            },
        )
        // The exact tempo, still and readable (the weight shows it on the scale).
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
            Text("${bpm.roundToInt()}", fontSize = 28.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = TextHi)
            Text(" bpm", fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}
