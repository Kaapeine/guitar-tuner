package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.SongLibrary
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private const val RATE = NativeEngine.SAMPLE_RATE.toFloat()

/** How much of the song the close-up shows. */
private const val WINDOW_S = 8f
private val Dim = TextLo.copy(alpha = 0.4f)

/** Loudest peak in song frames [from, to). */
private fun peakIn(peaks: FloatArray, from: Float, to: Float): Float {
    val a = floor(from / SongLibrary.PEAK_FRAMES).toInt().coerceAtLeast(0)
    val b = max(a + 1, (to / SongLibrary.PEAK_FRAMES).toInt()).coerceAtMost(peaks.size)
    var p = 0f
    for (k in a until b) p = max(p, peaks[k])
    return p
}

/**
 * The position in seconds, moving smoothly every display frame: the engine is only asked 30 times a
 * second, so run at song speed in between and drift toward what it says.
 */
@Composable
private fun smoothPosition(player: PracticeViewModel.Player): FloatState {
    val shown = remember(player.song.id) { mutableFloatStateOf(player.position / RATE) }
    val target by rememberUpdatedState(player.position / RATE)
    LaunchedEffect(player.song.id, player.playing) {
        if (!player.playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            val next = shown.floatValue + (now - last) / 1e9f
            last = now
            val error = target - next
            shown.floatValue = if (abs(error) > 0.2f) target else next + error * 0.1f
        }
    }
    LaunchedEffect(player.playing, player.position) { if (!player.playing) shown.floatValue = target }
    return shown
}

/** The shortest loop that can be set. */
private const val MIN_LOOP = NativeEngine.SAMPLE_RATE / 2L

/** The loop between a fixed end and the one being dragged, which may cross it. */
private fun loopBetween(fixed: Long, dragged: Long, frames: Long): LongRange {
    var a = min(fixed, dragged)
    var b = max(fixed, dragged)
    if (b - a < MIN_LOOP) if (dragged >= fixed) b = a + MIN_LOOP else a = b - MIN_LOOP
    if (b > frames) { a -= b - frames; b = frames }
    if (a < 0) { b -= a; a = 0 }
    return a..b.coerceAtMost(frames)
}

/**
 * Sideways drags, told where the finger first touched: the usual detector only starts once it has moved a
 * little, which on the strip is already seconds away. [onEnd] gets false if the drag was interrupted.
 */
private suspend fun PointerInputScope.detectDragsFromDown(
    onStart: (Offset) -> Unit,
    onDrag: (x: Float, dx: Float) -> Unit,
    onEnd: (Boolean) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    var over = 0f
    val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, past -> change.consume(); over = past }
        ?: return@awaitEachGesture
    var finished = false
    try {
        onStart(down.position)
        onDrag(first.position.x, over)
        finished = horizontalDrag(first.id) {
            onDrag(it.position.x, it.positionChange().x)
            it.consume()
        }
    } finally {
        onEnd(finished)
    }
}

/**
 * A few seconds around what's being heard, scrolling under a fixed line. Drag to scrub, or drag a loop
 * end's handle, at the bottom, to move it.
 */
@Composable
fun WaveformCloseUp(
    player: PracticeViewModel.Player,
    onSeek: (Long) -> Unit,
    /** The loop while it's dragged; null when that ends. */
    onLoopDraft: (LongRange?) -> Unit,
    onLoop: (Long, Long) -> Unit,
    modifier: Modifier,
) {
    val position = smoothPosition(player)
    val cur by rememberUpdatedState(player)
    val seek by rememberUpdatedState(onSeek)
    val draft by rememberUpdatedState(onLoopDraft)
    val loop by rememberUpdatedState(onLoop)
    // The view stands still while a loop end is dragged, even if the song plays on.
    var held by remember(player.song.id) { mutableStateOf<Float?>(null) }
    Canvas(
        modifier.pointerInput(player.song.id) {
            var at = 0f
            var fixed: Long? = null
            var made: LongRange? = null
            fun frameAt(x: Float) = (((held ?: position.floatValue) + (x / size.width - 0.5f) * WINDOW_S) * RATE).toLong()
            fun locked() = cur.recording || !cur.loaded
            detectDragsFromDown(
                onStart = { down ->
                    at = position.floatValue
                    made = null
                    val a = cur.loopA
                    val b = cur.loopB
                    val reach = 28.dp.toPx() / size.width * WINDOW_S * RATE
                    val touched = frameAt(down.x)
                    fixed = if (a == null || b == null || locked() || down.y < size.height - 64.dp.toPx()) {
                        null
                    } else if (min(abs(touched - a), abs(touched - b)) > reach) {
                        null
                    } else if (abs(touched - a) < abs(touched - b)) b else a
                    if (fixed != null) held = at
                },
                onDrag = { x, dx ->
                    val f = fixed
                    if (locked()) {
                        // Only looking.
                    } else if (f != null) {
                        made = loopBetween(f, frameAt(x).coerceIn(0, cur.frames), cur.frames)
                        draft(made)
                    } else {
                        at = (at - dx / size.width * WINDOW_S).coerceIn(0f, cur.frames / RATE)
                        seek((at * RATE).toLong())
                    }
                },
                onEnd = { finished ->
                    held = null
                    draft(null)
                    made?.let { if (finished) loop(it.first, it.last) }
                },
            )
        },
    ) {
        val perPx = WINDOW_S * RATE / size.width // song frames per pixel
        val left = (held ?: position.floatValue) * RATE - size.width / 2 * perPx
        fun x(frame: Float) = (frame - left) / perPx
        loopShade(player, ::x)
        val step = 4.dp.toPx()
        val bar = 2.5.dp.toPx()
        // Bars are fixed to the song, not the screen, so they slide instead of flickering.
        val stepFrames = step * perPx
        var f = floor(max(0f, left) / stepFrames) * stepFrames
        while (f < player.frames && x(f) < size.width) {
            val h = max(bar, peakIn(player.peaks, f, f + stepFrames) * size.height * 0.86f)
            val px = x(f) + step / 2
            drawLine(
                if (px <= center.x) TextHi else TextLo,
                Offset(px, center.y - (h - bar) / 2),
                Offset(px, center.y + (h - bar) / 2 + 0.01f),
                bar,
                StrokeCap.Round,
            )
            f += stepFrames
        }
        takeLine(player, ::x)
        if (held == null) {
            drawLine(Color.White, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx())
            drawCircle(Color.White, 4.dp.toPx(), Offset(center.x, 4.dp.toPx()))
        }
        loopEnds(player, 8.dp.toPx(), ::x)
    }
}

/** The whole song in a strip. Tap to go there; drag across a part to loop it, or drag a loop's end to move it. */
@Composable
fun WaveformOverview(
    player: PracticeViewModel.Player,
    onSeek: (Long) -> Unit,
    onLoopDraft: (LongRange?) -> Unit,
    onLoop: (Long, Long) -> Unit,
    modifier: Modifier,
) {
    val frames = player.frames
    val cur by rememberUpdatedState(player)
    val seek by rememberUpdatedState(onSeek)
    val draft by rememberUpdatedState(onLoopDraft)
    val loop by rememberUpdatedState(onLoop)
    fun locked() = cur.recording || !cur.loaded
    fun frameAt(x: Float, width: Int) = (x / width * frames).toLong().coerceIn(0, frames)
    Canvas(
        modifier
            // Loops often start at the very beginning, where Android's back swipe would take the drag.
            .systemGestureExclusion()
            .semantics {
                contentDescription = "Song"
                // Dragging needs sight, so the ends can also be set at what's being heard.
                customActions = listOf(
                    CustomAccessibilityAction("Start loop here") {
                        val b = cur.loopB?.takeIf { it > cur.position } ?: cur.frames
                        loop(cur.position, b)
                        true
                    },
                    CustomAccessibilityAction("End loop here") {
                        loop(cur.loopA?.takeIf { it < cur.position } ?: 0, cur.position)
                        true
                    },
                )
            }
            .pointerInput(frames) { detectTapGestures { if (!locked()) seek(frameAt(it.x, size.width)) } }
            .pointerInput(frames) {
                var fixed = 0L
                var made: LongRange? = null
                detectDragsFromDown(
                    onStart = { down ->
                        made = null
                        val a = cur.loopA
                        val b = cur.loopB
                        val touched = frameAt(down.x, size.width)
                        val reach = 16.dp.toPx() / size.width * frames
                        fixed = if (a == null || b == null || min(abs(touched - a), abs(touched - b)) > reach) {
                            touched
                        } else if (abs(touched - a) < abs(touched - b)) b else a
                    },
                    onDrag = { x, _ ->
                        if (!locked()) {
                            made = loopBetween(fixed, frameAt(x, size.width), frames)
                            draft(made)
                        }
                    },
                    onEnd = { finished ->
                        draft(null)
                        made?.let { if (finished) loop(it.first, it.last) }
                    },
                )
            },
    ) {
        if (frames <= 0) return@Canvas
        fun x(frame: Float) = frame / frames * size.width
        loopShade(player, ::x)
        bars(player.peaks, frames, playedTo = x(player.position.toFloat()))
        takeLine(player, ::x)
        val p = x(player.position.toFloat())
        drawLine(Color.White, Offset(p, 0f), Offset(p, size.height), 1.5.dp.toPx())
        loopEnds(player, 5.dp.toPx(), ::x)
    }
}

/** A song's shape, for lists. */
@Composable
fun WaveformThumb(peaks: FloatArray, frames: Long, modifier: Modifier) {
    Canvas(modifier) { bars(peaks, frames, playedTo = size.width) }
}

private fun DrawScope.bars(peaks: FloatArray, frames: Long, playedTo: Float) {
    if (peaks.isEmpty() || frames <= 0) return
    val n = max(1, (size.width / 3.dp.toPx()).toInt())
    val step = size.width / n
    val bar = 1.5.dp.toPx()
    for (i in 0 until n) {
        val h = max(bar, peakIn(peaks, i.toFloat() / n * frames, (i + 1f) / n * frames) * size.height * 0.9f)
        drawRect(if (i * step <= playedTo) TextLo else Dim, Offset(i * step, center.y - h / 2), Size(bar, h))
    }
}

private fun DrawScope.loopShade(player: PracticeViewModel.Player, x: (Float) -> Float) {
    val a = player.loopA ?: return
    val b = player.loopB ?: return
    val x0 = x(a.toFloat()).coerceIn(0f, size.width)
    val x1 = x(b.toFloat()).coerceIn(0f, size.width)
    if (x1 > x0) drawRect(Blue.copy(alpha = if (player.loopOn) 0.35f else 0.15f), Offset(x0, 0f), Size(x1 - x0, size.height))
}

/** A line at each end of the loop, with a handle at the bottom to drag it by. */
private fun DrawScope.loopEnds(player: PracticeViewModel.Player, handle: Float, x: (Float) -> Float) {
    for (m in listOfNotNull(player.loopA, player.loopB)) {
        val at = x(m.toFloat())
        if (at < -handle || at > size.width + handle) continue
        drawLine(Blue, Offset(at, 0f), Offset(at, size.height), 2.dp.toPx())
        val c = Offset(at, size.height - handle)
        drawCircle(Blue, handle, c)
        drawCircle(TextHi, handle, c, style = Stroke(1.5.dp.toPx()))
    }
}

/** Where the take is, as a line along the bottom. */
private fun DrawScope.takeLine(player: PracticeViewModel.Player, x: (Float) -> Float) {
    val t = player.take ?: return
    val x0 = x(t.start.coerceAtLeast(0).toFloat()).coerceIn(0f, size.width)
    val x1 = x((t.start + t.frames).coerceAtMost(player.frames).toFloat()).coerceIn(0f, size.width)
    val h = 2.dp.toPx()
    if (x1 > x0) drawRect(TextHi, Offset(x0, size.height - h), Size(x1 - x0, h))
}
