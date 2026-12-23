package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.SongLibrary
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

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

/** A few seconds around what's being heard, scrolling under a fixed line. Drag to scrub. */
@Composable
fun WaveformCloseUp(player: PracticeViewModel.Player, onSeek: (Long) -> Unit, modifier: Modifier) {
    val position = smoothPosition(player)
    val seek by rememberUpdatedState(onSeek)
    val locked by rememberUpdatedState(player.recording || !player.loaded)
    Canvas(
        modifier.pointerInput(player.song.id) {
            var at = 0f
            detectHorizontalDragGestures(onDragStart = { at = position.floatValue }) { change, dx ->
                change.consume()
                if (locked) return@detectHorizontalDragGestures
                at = (at - dx / size.width * WINDOW_S).coerceIn(0f, player.frames / RATE)
                seek((at * RATE).toLong())
            }
        },
    ) {
        val perPx = WINDOW_S * RATE / size.width // song frames per pixel
        val left = position.floatValue * RATE - size.width / 2 * perPx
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
        loopLines(player, ::x)
        drawLine(Color.White, Offset(center.x, 0f), Offset(center.x, size.height), 2.dp.toPx())
        drawCircle(Color.White, 4.dp.toPx(), Offset(center.x, 4.dp.toPx()))
    }
}

/** The whole song in a strip. Tap or drag to go there. */
@Composable
fun WaveformOverview(player: PracticeViewModel.Player, onSeek: (Long) -> Unit, modifier: Modifier) {
    val frames = player.frames
    val seek by rememberUpdatedState(onSeek)
    val locked by rememberUpdatedState(player.recording || !player.loaded)
    fun go(x: Float, width: Int) {
        if (!locked) seek((x / width * frames).toLong().coerceIn(0, frames))
    }
    Canvas(
        modifier
            .pointerInput(frames) { detectTapGestures { go(it.x, size.width) } }
            .pointerInput(frames) { detectHorizontalDragGestures { c, _ -> c.consume(); go(c.position.x, size.width) } },
    ) {
        if (frames <= 0) return@Canvas
        fun x(frame: Float) = frame / frames * size.width
        loopShade(player, ::x)
        bars(player.peaks, frames, playedTo = x(player.position.toFloat()))
        takeLine(player, ::x)
        loopLines(player, ::x)
        val p = x(player.position.toFloat())
        drawLine(Color.White, Offset(p, 0f), Offset(p, size.height), 1.5.dp.toPx())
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

private fun DrawScope.loopLines(player: PracticeViewModel.Player, x: (Float) -> Float) {
    for (m in listOfNotNull(player.loopA, player.loopB)) {
        val at = x(m.toFloat())
        if (at in 0f..size.width) drawLine(Blue, Offset(at, 0f), Offset(at, size.height), 2.dp.toPx())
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
