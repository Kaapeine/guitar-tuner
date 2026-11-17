package com.vathsa.tuner.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.vathsa.tuner.audio.MetronomePlayer
import com.vathsa.tuner.dsp.Accent
import com.vathsa.tuner.dsp.MetronomeRenderer
import com.vathsa.tuner.settings.MetronomePrefs
import kotlin.math.exp

/**
 * What the metronome sounds like *right now*, for drawing: updated once per display frame
 * from the audio clock (what the speaker is playing, not when it was computed), so every
 * visual lines up with the sound. Shared by the dial and pendulum tabs.
 */
@Stable
class MetronomeClock(private val sampleRate: Int) {
    /** Beat of the bar being heard (null before the first). */
    var lit by mutableStateOf<Int?>(null)
        internal set

    /** Seconds since start; kept after stopping. */
    var elapsed by mutableIntStateOf(0)
        internal set

    /** Tempo of the beat being heard (moves with the speed trainer). */
    var liveBpm by mutableStateOf<Double?>(null)
        internal set

    /** 1 right on a beat, decaying to 0 within ~200 ms; accents start brighter. */
    var flash by mutableFloatStateOf(0f)
        internal set

    /**
     * Continuous beat count: whole numbers on beats. Starts at [startPhase] and the first beat
     * is at [firstBeatPhase], so a pendulum let go mid-swing reaches its end on the first click.
     */
    var phase by mutableDoubleStateOf(0.0)
        internal set

    internal var startPhase = 0.0
    internal var firstBeatPhase = 0.0

    fun intervalFrames(bpm: Double) = 60.0 * sampleRate / bpm

    /**
     * Prepares for a start at [startPhase] (fractional beats); returns how many frames until
     * the first beat, for [MetronomeRenderer.reset]. 0 → the first beat plays immediately.
     */
    fun prepareStart(startPhase: Double, bpm: Double): Double {
        val first = kotlin.math.ceil(startPhase - 1e-6)
        this.startPhase = startPhase
        firstBeatPhase = first
        phase = startPhase
        elapsed = 0
        return (first - startPhase) * intervalFrames(bpm)
    }
}

@Composable
fun rememberMetronomeClock(
    sampleRate: Int,
    playing: Boolean,
    prefs: MetronomePrefs,
    position: () -> MetronomePlayer.Position?,
    onBeatHeard: (MetronomeRenderer.Beat) -> Unit,
): MetronomeClock {
    val clock = remember(sampleRate) { MetronomeClock(sampleRate) }
    val current by rememberUpdatedState(prefs)
    val poll by rememberUpdatedState(position)
    val heard by rememberUpdatedState(onBeatHeard)
    LaunchedEffect(playing, clock) {
        clock.lit = null
        clock.liveBpm = null
        clock.flash = 0f
        if (!playing) return@LaunchedEffect
        var lastSerial = -1L
        var beatAtNanos = 0L
        var beatStrength = 0f
        while (true) {
            val now = withFrameNanos { it }
            val pos = poll() ?: continue
            val f = pos.frame.coerceAtLeast(0)
            clock.elapsed = (f / sampleRate).toInt()
            val b = pos.beat
            if (b == null) {
                clock.phase = clock.startPhase + f / clock.intervalFrames(current.bpm.toDouble())
                continue
            }
            if (b.serial != lastSerial) {
                lastSerial = b.serial
                heard(b)
                beatAtNanos = now
                beatStrength = when {
                    !b.audible -> 0.25f
                    b.accent == Accent.Loud -> 1f
                    else -> 0.6f
                }
            }
            clock.lit = b.beatInBar
            clock.liveBpm = b.bpm
            clock.flash = beatStrength * exp(-(now - beatAtNanos) / 70e6).toFloat()
            // The trainer sets its own tempo; otherwise a tempo change applies at once.
            val tempo = if (current.trainerOn) b.bpm else current.bpm.toDouble()
            clock.phase = clock.firstBeatPhase + b.serial +
                ((f - b.frame) / clock.intervalFrames(tempo)).coerceIn(0.0, 1.0)
        }
    }
    return clock
}

/** m:ss, or h:mm:ss past an hour. */
fun formatElapsed(seconds: Int): String {
    val h = seconds / 3600
    val m = seconds / 60 % 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
