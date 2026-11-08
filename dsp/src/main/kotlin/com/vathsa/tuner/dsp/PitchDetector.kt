package com.vathsa.tuner.dsp

/** A detected fundamental frequency. [confidence] is in 0..1, higher is better. */
data class PitchResult(val frequencyHz: Double, val confidence: Double)

/**
 * Common interface for every pitch algorithm (YIN now, neural models later), so the
 * app and the eval harness can swap them freely.
 */
interface PitchDetector {
    val sampleRate: Int

    /** Number of samples [detect] expects per call. */
    val frameSize: Int

    /** Returns the fundamental of [frame], or null if there's no confident pitch. */
    fun detect(frame: FloatArray): PitchResult?
}
