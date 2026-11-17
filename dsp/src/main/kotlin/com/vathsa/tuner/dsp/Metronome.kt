package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/** How one beat of the bar sounds. */
enum class Accent { Loud, Normal, Mute;

    /** Tap order on a beat dot: loud → normal → mute → loud. */
    fun next() = entries[(ordinal + 1) % entries.size]
}

enum class ClickSound(val label: String) { Classic("Classic"), Wood("Wood"), Tick("Tick") }

/** Every [everyBars] bars, move the tempo [stepBpm] toward [targetBpm] (up or down). */
data class SpeedTrainer(val stepBpm: Int = 5, val everyBars: Int = 4, val targetBpm: Int = 160)

/** Play [playBars] bars, then [muteBars] silent bars, repeating: tests your inner time. */
data class GapBars(val playBars: Int = 3, val muteBars: Int = 1)

/** Italian tempo marking for [bpm], using the common metronome ranges. */
fun tempoName(bpm: Double): String = when {
    bpm < 40 -> "Grave"
    bpm < 60 -> "Largo"
    bpm < 66 -> "Larghetto"
    bpm < 76 -> "Adagio"
    bpm < 108 -> "Andante"
    bpm < 120 -> "Moderato"
    bpm < 168 -> "Allegro"
    bpm < 200 -> "Presto"
    else -> "Prestissimo"
}

/**
 * Sample-accurate metronome: writes clicks into audio buffers at exact sample positions,
 * so timing depends only on the sample clock, never on thread scheduling.
 *
 * Beat times are exact fractional frames (e.g. 61276.6 at 47 BPM / 48 kHz); each click
 * starts at the first whole frame at or after its time. Times are computed as
 * anchor + n·interval from the last tempo change, so rounding never accumulates into drift.
 *
 * Every public setting may be changed from another thread while [render] runs; it applies
 * from the next buffer. A new [bpm] is measured from the last beat. The [trainer] changes
 * tempo exactly on a bar line.
 */
class MetronomeRenderer(val sampleRate: Int) {
    /**
     * One beat, as rendered. [frame] counts from the last [reset]; [bpm] is the tempo it was
     * played at (differs from [MetronomeRenderer.bpm] while the trainer is running).
     */
    data class Beat(
        val frame: Long,
        val serial: Long,
        val beatInBar: Int,
        val bpm: Double = 120.0,
        val accent: Accent = Accent.Normal,
        /** Silent because it's in a gap bar (the beat still counts, for the visuals). */
        val gap: Boolean = false,
    ) {
        /** True if this beat makes a sound. */
        val audible get() = !gap && accent != Accent.Mute
    }

    /** The starting tempo. With the trainer on, the tempo moves away from it bar by bar. */
    @Volatile
    var bpm: Double = 120.0
        set(value) {
            field = value.coerceIn(MIN_BPM, MAX_BPM)
        }

    /** One entry per beat of the bar. */
    @Volatile
    var pattern: List<Accent> = defaultPattern(4)
        set(value) {
            field = if (value.isEmpty()) defaultPattern(1) else value.take(MAX_BEATS_PER_BAR)
        }

    /** Bar length; growing it adds normal beats, shrinking drops beats from the end. */
    var beatsPerBar: Int
        get() = pattern.size
        set(value) {
            pattern = resize(pattern, value)
        }

    @Volatile var trainer: SpeedTrainer? = null
    @Volatile var gapBars: GapBars? = null

    @Volatile
    var sound: ClickSound = ClickSound.Classic
        set(value) {
            field = value
            clicks = clicksFor(value, sampleRate)
        }

    /** Louder output: drives the click into a soft limiter, so peaks stay within ±1. */
    @Volatile var boost: Boolean = false

    @Volatile private var clicks: Pair<FloatArray, FloatArray> = clicksFor(ClickSound.Classic, sampleRate)

    private var frame = 0L
    /**
     * Beats since the last tempo change sit at anchor + n·interval. Computing each one from
     * the anchor (not by adding the interval over and over) keeps floating-point error from
     * building up: after 94 additions at 47 BPM the sum was already a hair past the frame.
     */
    private var anchor = Double.NaN
    private var anchorInterval = Double.NaN
    private var beatsSinceAnchor = 0L
    private var firstBeatAt = 0.0
    private var beatInBar = -1
    private var serial = -1L
    private var bar = -1L
    /** Tempo actually playing; equals [bpm] unless the trainer has moved it. */
    private var playingBpm = Double.NaN
    /** The [bpm] value [playingBpm] was last reset from, to notice the user changing it. */
    private var lastUserBpm = Double.NaN
    /** Bars since [playingBpm] was last set by the user (the trainer counts these). */
    private var barsAtTempo = 0L
    private var sounding: FloatArray? = null
    private var soundPos = 0

    /**
     * Start over: beat 1 (accented) plays [firstBeatDelayFrames] after the next [render]
     * begins. A delay lets a swing of the pendulum reach its end before the first click.
     */
    fun reset(firstBeatDelayFrames: Double = 0.0) {
        frame = 0
        anchor = Double.NaN
        anchorInterval = Double.NaN
        beatsSinceAnchor = 0
        firstBeatAt = firstBeatDelayFrames.coerceAtLeast(0.0)
        beatInBar = -1
        serial = -1
        bar = -1
        playingBpm = Double.NaN
        lastUserBpm = Double.NaN
        barsAtTempo = 0
        sounding = null
        soundPos = 0
    }

    /** Fills `out[0 until count]` and calls [onBeat] for each beat that starts in it. */
    fun render(out: FloatArray, count: Int = out.size, onBeat: (Beat) -> Unit = {}) {
        val userBpm = bpm
        if (userBpm != lastUserBpm) {
            // The user set a tempo: play it, and restart the trainer's bar count from it.
            lastUserBpm = userBpm
            playingBpm = userBpm
            // Mid-bar, the bar line ahead ends a partial bar; it mustn't count as a whole one.
            barsAtTempo = if (bar >= 0) -1 else 0
        }
        var interval = 60.0 * sampleRate / playingBpm
        if (!anchor.isNaN() && interval != anchorInterval) reanchor(interval)

        val pat = pattern
        val train = trainer
        val gap = gapBars
        val (loud, normal) = clicks
        val drive = if (boost) BOOST else 1f

        for (i in 0 until count) {
            val next = if (anchor.isNaN()) firstBeatAt else anchor + (beatsSinceAnchor + 1) * interval
            // The tiny epsilon keeps an exact integer (e.g. 5292000.0000000005) on its own frame.
            if (frame >= ceil(next - 1e-6)) {
                if (anchor.isNaN()) {
                    anchor = next
                    anchorInterval = interval
                    beatsSinceAnchor = 0
                } else if (next < frame - 1) {
                    // After a big tempo increase the next beat is already in the past:
                    // play it now (not a burst of overdue beats) and anchor here.
                    anchor = frame.toDouble()
                    anchorInterval = interval
                    beatsSinceAnchor = 0
                } else {
                    beatsSinceAnchor++
                }
                serial++
                beatInBar = (beatInBar + 1) % pat.size
                if (beatInBar == 0) {
                    bar++
                    if (bar > 0) barsAtTempo++
                    if (train != null && barsAtTempo > 0 && barsAtTempo % train.everyBars.coerceAtLeast(1) == 0L) {
                        val stepped = stepToward(playingBpm, train)
                        if (stepped != playingBpm) {
                            // New tempo from this bar line on: anchor exactly on this beat.
                            playingBpm = stepped
                            interval = 60.0 * sampleRate / playingBpm
                            reanchor(interval)
                        }
                    }
                }
                val accent = pat[beatInBar]
                val inGap = gap != null && gap.muteBars > 0 &&
                    bar % (gap.playBars.coerceAtLeast(1) + gap.muteBars) >= gap.playBars.coerceAtLeast(1)
                val beat = Beat(frame, serial, beatInBar, playingBpm, accent, inGap)
                sounding = when {
                    !beat.audible -> null
                    accent == Accent.Loud -> loud
                    else -> normal
                }
                soundPos = 0
                onBeat(beat)
            }
            val s = sounding
            val x = if (s != null && soundPos < s.size) s[soundPos++] else 0f
            out[i] = if (drive == 1f) x else tanh(drive * x)
            frame++
        }
    }

    /** Restart the anchor at the last beat with a new [interval]. */
    private fun reanchor(interval: Double) {
        anchor += beatsSinceAnchor * anchorInterval
        beatsSinceAnchor = 0
        anchorInterval = interval
    }

    companion object {
        const val MIN_BPM = 30.0
        const val MAX_BPM = 250.0
        const val MAX_BEATS_PER_BAR = 12
        /** Gain into the tanh limiter when boosted: a normal click comes out ~1.6× louder. */
        const val BOOST = 2.5f

        fun defaultPattern(beats: Int): List<Accent> =
            List(beats.coerceIn(1, MAX_BEATS_PER_BAR)) { if (it == 0) Accent.Loud else Accent.Normal }

        fun resize(pattern: List<Accent>, beats: Int): List<Accent> {
            val n = beats.coerceIn(1, MAX_BEATS_PER_BAR)
            return List(n) { pattern.getOrElse(it) { i -> if (i == 0) Accent.Loud else Accent.Normal } }
        }

        /** Pattern as a short string for storage, e.g. "LNNM". */
        fun encode(pattern: List<Accent>) = pattern.joinToString("") { it.name.take(1) }

        fun decode(s: String?): List<Accent>? {
            if (s.isNullOrEmpty() || s.length > MAX_BEATS_PER_BAR) return null
            return s.map { c -> Accent.entries.firstOrNull { it.name[0] == c } ?: return null }
        }

        private fun stepToward(bpm: Double, t: SpeedTrainer): Double {
            val target = t.targetBpm.toDouble().coerceIn(MIN_BPM, MAX_BPM)
            val step = t.stepBpm.coerceAtLeast(1)
            return if (bpm < target) min(target, bpm + step) else maxOf(target, bpm - step)
        }

        /** (loud, normal) click samples for [sound]. */
        fun clicksFor(sound: ClickSound, sampleRate: Int): Pair<FloatArray, FloatArray> = when (sound) {
            ClickSound.Classic -> sineClick(sampleRate, 1760.0, 0.9f) to sineClick(sampleRate, 1175.0, 0.55f)
            ClickSound.Wood -> woodClick(sampleRate, 1230.0, 0.9f) to woodClick(sampleRate, 820.0, 0.6f)
            ClickSound.Tick -> tickClick(sampleRate, 5000.0, 0.9f) to tickClick(sampleRate, 3500.0, 0.55f)
        }

        /** A short sine "tick": 1 ms fade-in (no pop), then a fast exponential decay. */
        fun sineClick(sampleRate: Int, freqHz: Double, gain: Float): FloatArray {
            val n = sampleRate * 35 / 1000
            val attack = sampleRate / 1000
            val tau = sampleRate * 0.006
            return FloatArray(n) { i ->
                val env = min(1.0, i.toDouble() / attack) * exp(-i / tau)
                (gain * env * sin(2 * PI * freqHz * i / sampleRate)).toFloat()
            }
        }

        /**
         * Woodblock, ported from the vthsa.in metronome: a triangle wave sweeping
         * exponentially from [freqHz] down to a third of it over 40 ms, under a 2 ms attack
         * and 80 ms exponential decay, plus a 20 ms burst of noise band-passed at 2.6 kHz.
         */
        fun woodClick(sampleRate: Int, freqHz: Double, gain: Float): FloatArray {
            val n = sampleRate * 90 / 1000
            val out = DoubleArray(n)
            var phase = 0.0
            val sweep = 0.040 * sampleRate
            val end = freqHz * 280 / 820
            for (i in 0 until n) {
                val t = i.toDouble() / sampleRate
                val f = freqHz * (end / freqHz).pow(min(1.0, i / sweep))
                phase = (phase + f / sampleRate) % 1.0
                val tri = 4 * kotlin.math.abs(phase - 0.5) - 1
                // exponentialRamp 1e-4 → 1 over 2 ms, then 1 → 1e-4 by 80 ms.
                val env = if (t < 0.002) 1e-4 * (1e4).pow(t / 0.002) else (1e-4).pow((t - 0.002) / 0.078)
                out[i] = tri * env
            }
            val noise = bandpassedNoise(sampleRate, 0.020, 2600.0, 1.0, seed = 7)
            for (i in noise.indices) out[i] += 0.35 / 0.6 * noise[i]
            return normalize(out, gain)
        }

        /** A crisp, hi-hat-like tick: 15 ms of noise, band-passed high, quadratic decay. */
        fun tickClick(sampleRate: Int, centerHz: Double, gain: Float): FloatArray =
            normalize(bandpassedNoise(sampleRate, 0.015, centerHz, 1.5, seed = 3), gain)

        /** White noise × (1 − t/T)², through a band-pass biquad (RBJ cookbook). Deterministic. */
        private fun bandpassedNoise(sampleRate: Int, seconds: Double, centerHz: Double, q: Double, seed: Int): DoubleArray {
            val n = (sampleRate * seconds).toInt()
            val rnd = Random(seed)
            val w0 = 2 * PI * centerHz / sampleRate
            val alpha = sin(w0) / (2 * q)
            val a0 = 1 + alpha
            val b0 = alpha / a0
            val b2 = -alpha / a0
            val a1 = -2 * kotlin.math.cos(w0) / a0
            val a2 = (1 - alpha) / a0
            var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
            return DoubleArray(n) { i ->
                val env = (1 - i.toDouble() / n).let { it * it }
                val x = (rnd.nextDouble() * 2 - 1) * env
                val y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2
                x2 = x1; x1 = x; y2 = y1; y1 = y
                y
            }
        }

        private fun normalize(x: DoubleArray, gain: Float): FloatArray {
            val peak = x.maxOf { kotlin.math.abs(it) }.takeIf { it > 0 } ?: 1.0
            return FloatArray(x.size) { (gain * x[it] / peak).toFloat() }
        }
    }
}

/** Tap tempo: BPM from the average interval of the last few taps. */
class TapTempo(private val maxGapMillis: Long = 2000, private val maxIntervals: Int = 4) {
    private val taps = ArrayDeque<Long>()

    /** Records a tap at [nowMillis]; returns the BPM once there are two taps, else null. */
    fun tap(nowMillis: Long): Double? {
        // A long pause means a new tempo, not a very slow one.
        if (taps.isNotEmpty() && nowMillis - taps.last() > maxGapMillis) taps.clear()
        taps.addLast(nowMillis)
        while (taps.size > maxIntervals + 1) taps.removeFirst()
        if (taps.size < 2) return null
        val span = taps.last() - taps.first()
        return if (span <= 0) null else 60_000.0 * (taps.size - 1) / span
    }
}
