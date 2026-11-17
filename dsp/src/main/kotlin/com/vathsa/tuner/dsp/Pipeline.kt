package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Turns an arbitrary-sized stream of sample chunks into overlapping frames of
 * [frameSize], advancing by [hop] samples each time.
 *
 * The frame passed to the callback is an internal buffer that is overwritten right
 * after the callback returns, so process it synchronously and don't keep a reference.
 */
class FrameSlicer(val frameSize: Int, val hop: Int) {
    init {
        require(hop in 1..frameSize) { "hop must be in 1..frameSize" }
    }

    private val buffer = FloatArray(frameSize)
    private var filled = 0

    fun push(samples: FloatArray, count: Int = samples.size, onFrame: (FloatArray) -> Unit) {
        var i = 0
        while (i < count) {
            val n = min(count - i, frameSize - filled)
            samples.copyInto(buffer, destinationOffset = filled, startIndex = i, endIndex = i + n)
            filled += n
            i += n
            if (filled == frameSize) {
                onFrame(buffer)
                buffer.copyInto(buffer, destinationOffset = 0, startIndex = hop, endIndex = frameSize)
                filled = frameSize - hop
            }
        }
    }

    fun reset() {
        filled = 0
    }
}

/** RMS level of [frame] in dBFS (0 = full scale; silence floors at −180). */
fun rmsDb(frame: FloatArray): Double {
    var sum = 0.0
    for (s in frame) sum += s.toDouble() * s
    val rms = sqrt(sum / frame.size)
    return 20 * log10(max(rms, 1e-9))
}

/** Decides per frame whether there's enough signal to bother detecting pitch. */
interface Gate {
    val isOpen: Boolean

    /** Current opening threshold, dBFS. */
    val openDb: Double

    fun update(levelDb: Double): Boolean
    fun reset()
}

/**
 * Fixed-threshold gate with hysteresis: opens at [openDb], closes only once the level
 * falls below [closeDb], so a decaying string doesn't flicker the display.
 */
class NoiseGate(override val openDb: Double = -50.0, val closeDb: Double = -55.0) : Gate {
    init {
        require(closeDb <= openDb) { "closeDb must be <= openDb" }
    }

    override var isOpen = false
        private set

    override fun update(levelDb: Double): Boolean {
        isOpen = if (isOpen) levelDb >= closeDb else levelDb >= openDb
        return isOpen
    }

    override fun reset() {
        isOpen = false
    }
}

/**
 * Gate that calibrates itself to the room. It tracks the noise floor (drops to any
 * quieter level instantly, creeps up at [riseDbPerSecond]) and opens [openMarginDb]
 * above it, closing [hysteresisDb] lower.
 *
 * Instant-fall / slow-rise means a ringing note barely moves the floor, while a quiet
 * moment between notes snaps it back to the real room level.
 */
class AdaptiveNoiseGate(
    framesPerSecond: Double,
    private val initialFloorDb: Double = -60.0,
    /**
     * Kept small on purpose: loudness is a poor way to tell a guitar from background noise
     * (an unplugged electric is quiet). Pitch steadiness/confidence in TunerEngine does the
     * real filtering; the gate just skips frames that are basically the room.
     */
    private val openMarginDb: Double = 6.0,
    private val hysteresisDb: Double = 5.0,
    riseDbPerSecond: Double = 2.0,
    /** Clamp: never more sensitive than this, even in a silent room. */
    private val minOpenDb: Double = -75.0,
    /** Clamp: never deafer than this, even in a loud room. */
    private val maxOpenDb: Double = -30.0,
) : Gate {
    private val risePerFrame = riseDbPerSecond / framesPerSecond

    var floorDb = initialFloorDb
        private set

    override var isOpen = false
        private set

    override val openDb: Double
        get() = (floorDb + openMarginDb).coerceIn(minOpenDb, maxOpenDb)

    override fun update(levelDb: Double): Boolean {
        floorDb = if (levelDb < floorDb) levelDb else minOf(levelDb, floorDb + risePerFrame)
        val open = openDb
        isOpen = if (isOpen) levelDb >= open - hysteresisDb else levelDb >= open
        return isOpen
    }

    override fun reset() {
        floorDb = initialFloorDb
        isOpen = false
    }
}

/**
 * Two-stage smoothing for a steady needle:
 *  1. Median over the last [medianSize] detections, which throws out one-off spikes
 *     like an octave error during the pick attack.
 *  2. Exponential moving average in the log-frequency (cents) domain.
 *
 * If the median jumps by more than [jumpCents] (you moved to another string), the
 * average snaps straight to the new pitch instead of sliding across.
 */
class PitchSmoother(
    private val medianSize: Int = 5,
    private val alpha: Double = 0.35,
    private val jumpCents: Double = 50.0,
) {
    private val history = ArrayDeque<Double>(medianSize)
    private val scratch = DoubleArray(medianSize)
    private var smoothed: Double? = null

    fun push(frequencyHz: Double): Double {
        history.addLast(frequencyHz)
        if (history.size > medianSize) history.removeFirst()

        for (i in history.indices) scratch[i] = history[i]
        scratch.sort(0, history.size)
        val median = scratch[history.size / 2]

        val prev = smoothed
        val next = if (prev == null || abs(cents(median, prev)) > jumpCents) {
            median
        } else {
            prev * (median / prev).pow(alpha)
        }
        smoothed = next
        return next
    }

    fun reset() {
        history.clear()
        smoothed = null
    }

    companion object {
        /**
         * Same smoothing in time at any frame rate. The defaults reproduce the values tuned
         * at hop 2048 / 48 kHz: a median over 5 frames and alpha 0.35.
         *
         * @param medianMillis median window length, truncated to whole frames.
         * @param timeConstantMillis EMA time constant: alpha = 1 − e^(−frame period / τ).
         */
        fun forFrameRate(
            framesPerSecond: Double,
            medianMillis: Double = 240.0,
            timeConstantMillis: Double = 99.04,
            jumpCents: Double = 50.0,
        ): PitchSmoother {
            val frameMillis = 1000.0 / framesPerSecond
            return PitchSmoother(
                medianSize = (medianMillis / frameMillis).toInt().coerceAtLeast(1),
                alpha = 1 - exp(-frameMillis / timeConstantMillis),
                jumpCents = jumpCents,
            )
        }
    }
}
