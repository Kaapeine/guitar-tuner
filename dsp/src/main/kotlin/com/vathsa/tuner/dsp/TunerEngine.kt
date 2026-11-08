package com.vathsa.tuner.dsp

import kotlin.math.abs

/**
 * The full pitch pipeline, independent of where the audio comes from:
 * raw chunks → frames → noise gate → pitch detector → smoother → [Update].
 *
 * Feed it whatever chunk sizes the mic delivers; it emits one [Update] per hop.
 * Not thread-safe: call [process] from one thread/coroutine at a time.
 */
class TunerEngine(
    private val detector: PitchDetector,
    hop: Int = detector.frameSize / 2,
    /** Defaults to a self-calibrating gate that follows the room's noise floor. */
    private val gate: Gate = AdaptiveNoiseGate(framesPerSecond = detector.sampleRate.toDouble() / hop),
    private val smoother: PitchSmoother = PitchSmoother(),
    holdMillis: Int = 800,
    /** Consecutive frames without a pitch before smoothing history is dropped. */
    private val resetAfterMisses: Int = 3,
    /**
     * Level rise over the last few frames that counts as a new pluck. Measured against the
     * quietest of the last 3 frames: with 50% overlap an attack is spread over 2–3 frames.
     */
    private val onsetRiseDb: Double = 6.0,
    /** After a pluck, the reading may move to any note for this long (incl. confirmation). */
    onsetWindowMillis: Int = 350,
    /** A different note that persists this long without a new pluck is accepted anyway. */
    maxContradictMillis: Int = 1500,
    /** Bigger moves than this count as "a different note" rather than tuning drift. */
    private val jumpCents: Double = 50.0,
    /**
     * A new note must be read this many frames in a row before it's shown. With 50% overlap
     * a click or tap lands in at most 2 frames, so 3 filters them out (~40 ms extra latency).
     */
    private val confirmFrames: Int = 3,
) {
    /**
     * @property levelDb input level of this frame, dBFS.
     * @property frequencyHz smoothed pitch, or null when nothing is playing.
     * @property held true when the signal is gone (several frames with no pitch) and we're
     *   still showing the last one.
     * @property gateDb the level the noise gate currently opens at, dBFS.
     */
    data class Update(
        val levelDb: Double,
        val frequencyHz: Double?,
        val confidence: Double,
        val held: Boolean,
        val gateDb: Double = Double.NaN,
    )

    val sampleRate: Int get() = detector.sampleRate

    private val slicer = FrameSlicer(detector.frameSize, hop)
    private val holdFrames = millisToFrames(holdMillis, hop)
    private val onsetWindowFrames = millisToFrames(onsetWindowMillis, hop)
    private val maxContradictFrames = millisToFrames(maxContradictMillis, hop)

    private var lastPitch: Double? = null
    private var lastConfidence = 0.0
    private var missedFrames = 0
    private val recentLevels = ArrayDeque<Double>(ONSET_LOOKBACK)
    private var framesSinceOnset = 0
    private var contradictFrames = 0
    private var candidate: Double? = null
    private var candidateCount = 0

    private fun millisToFrames(ms: Int, hop: Int) = (ms.toLong() * detector.sampleRate / 1000 / hop).toInt()

    fun process(samples: FloatArray, count: Int = samples.size): List<Update> {
        val out = ArrayList<Update>(count / slicer.hop + 1)
        slicer.push(samples, count) { frame -> out += processFrame(frame) }
        return out
    }

    fun reset() {
        slicer.reset()
        gate.reset()
        smoother.reset()
        lastPitch = null
        lastConfidence = 0.0
        missedFrames = 0
        recentLevels.clear()
        framesSinceOnset = 0
        contradictFrames = 0
        candidate = null
        candidateCount = 0
    }

    private fun processFrame(frame: FloatArray): Update {
        val level = rmsDb(frame)
        // A sudden level rise = a new pluck. Start smoothing fresh so the new note
        // isn't averaged with the old one.
        val quietest = recentLevels.minOrNull() ?: Double.NEGATIVE_INFINITY
        if (level - quietest >= onsetRiseDb) {
            framesSinceOnset = 0
            smoother.reset()
        } else {
            framesSinceOnset++
        }
        recentLevels.addLast(level)
        if (recentLevels.size > ONSET_LOOKBACK) recentLevels.removeFirst()

        val result = if (gate.update(level)) detector.detect(frame) else null

        if (result != null) {
            val f = result.frequencyHz
            val current = lastPitch
            val isNewNote = current == null || abs(cents(f, current)) > jumpCents
            if (isNewNote) {
                // Count consecutive frames agreeing on this new note.
                candidateCount = if (candidate?.let { abs(cents(f, it)) <= jumpCents } == true) candidateCount + 1 else 1
                candidate = f
                if (current != null) contradictFrames++

                // Show it only once it's been seen in enough frames in a row (filters clicks),
                // and, if a note is already showing, only after a new pluck: a different note
                // mid-decay is the fading string being misread (octave slips, junk near the
                // noise floor), unless it persists long enough to be real.
                val confirmed = candidateCount >= confirmFrames
                val allowed = current == null ||
                    framesSinceOnset <= onsetWindowFrames ||
                    contradictFrames >= maxContradictFrames
                if (!confirmed || !allowed) {
                    missedFrames = 0
                    // Sound is present, so not "held": keep showing the current note as live.
                    return if (current != null) {
                        Update(level, current, lastConfidence, held = false, gateDb = gate.openDb)
                    } else {
                        Update(level, null, 0.0, held = false, gateDb = gate.openDb)
                    }
                }
                smoother.reset()
            }
            contradictFrames = 0
            candidate = null
            candidateCount = 0
            missedFrames = 0
            lastPitch = smoother.push(f)
            lastConfidence = result.confidence
            return Update(level, lastPitch, lastConfidence, held = false, gateDb = gate.openDb)
        }

        missedFrames++
        candidateCount = 0
        // A short gap (one noisy frame) keeps smoothing history; a real gap starts fresh,
        // so the next pluck isn't dragged toward the previous string.
        if (missedFrames == resetAfterMisses) smoother.reset()

        val pitch = lastPitch
        if (pitch != null && missedFrames <= holdFrames) {
            // One or two dropped frames mid-note aren't "sound gone": don't dim the display.
            val held = missedFrames >= resetAfterMisses
            return Update(level, pitch, lastConfidence, held = held, gateDb = gate.openDb)
        }
        lastPitch = null
        return Update(level, null, 0.0, held = false, gateDb = gate.openDb)
    }

    private companion object {
        const val ONSET_LOOKBACK = 3
    }
}
