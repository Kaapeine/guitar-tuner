package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Measures round-trip latency (output → speaker/headphones → mic → input) by playing a test
 * signal and finding it in what the mic captured.
 *
 * The engine plays [Plan.stimulus] and records the input in the same audio callbacks, so output
 * frame k and input frame k are handled at the same moment. A chirp emitted at output frame e
 * therefore shows up in the capture at e + L, where L is the round-trip latency in frames: the
 * offset a recording must be shifted back by to line up with the backing track, and the delay
 * you hear on your own voice when monitoring.
 *
 * The test signal is a short Hann-windowed linear chirp (frequency sweeping from [F0] to [F1]).
 * Its autocorrelation has one narrow peak, so cross-correlating the capture against it gives a
 * sharp maximum at the lag where it arrived, even through a phone speaker's uneven response.
 * The magnitude of the correlation is used, so a device that inverts polarity still matches.
 *
 * The chirp is played [REPEATS] times, [SPACING_S] apart. Each is searched for separately
 * within [MAX_LATENCY_S] of its emission; the result is accepted only if the copies agree.
 */
object LatencyCalibration {
    const val F0 = 300.0
    const val F1 = 6000.0
    const val CHIRP_S = 0.04
    const val LEAD_IN_S = 0.2
    const val SPACING_S = 0.7
    const val REPEATS = 3
    const val MAX_LATENCY_S = 0.5
    const val AMPLITUDE = 0.5f

    /**
     * Peak |correlation| must be this many times the median |correlation| in the search window.
     * Noise alone reaches about 6–8 over a 0.5 s window (the largest of ~24 000 near-Gaussian
     * values is ~4.3σ against a median |x| of ~0.67σ); a chirp heard clearly is far above.
     */
    const val MIN_PEAK_TO_MEDIAN = 15.0

    /** The copies' lags must agree to within this (seconds). */
    const val MAX_SPREAD_S = 0.001

    /**
     * @property stimulus mono samples to play from the start of the calibration.
     * @property emissions frame offsets in [stimulus] where each chirp starts.
     * @property captureFrames how many input frames to record.
     */
    class Plan(
        val sampleRate: Int,
        val chirp: FloatArray,
        val stimulus: FloatArray,
        val emissions: IntArray,
        val captureFrames: Int,
        val maxLagFrames: Int,
    )

    sealed interface Result {
        /** [lagFrames] is the median of the copies' lags; [lags] are all of them. */
        data class Measured(val lagFrames: Int, val sampleRate: Int, val lags: List<Int>, val peakToMedian: Double) : Result {
            val ms: Double get() = lagFrames * 1000.0 / sampleRate
        }

        /** Nothing clear enough was heard: too quiet, too noisy, or monitoring feedback. */
        data class NotHeard(val peakToMedian: Double) : Result

        /** Copies were heard but disagree (e.g. an echo won one of them). */
        data class Inconsistent(val lags: List<Int>, val sampleRate: Int) : Result
    }

    fun chirp(sampleRate: Int): FloatArray {
        val n = (CHIRP_S * sampleRate).toInt()
        val k = (F1 - F0) / CHIRP_S // sweep rate, Hz per second
        return FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val phase = 2 * PI * (F0 * t + 0.5 * k * t * t)
            val window = 0.5 - 0.5 * cos(2 * PI * i / (n - 1))
            (AMPLITUDE * window * sin(phase)).toFloat()
        }
    }

    fun plan(sampleRate: Int): Plan {
        val chirp = chirp(sampleRate)
        val lead = (LEAD_IN_S * sampleRate).toInt()
        val spacing = (SPACING_S * sampleRate).toInt()
        val maxLag = (MAX_LATENCY_S * sampleRate).toInt()
        require(spacing > maxLag + chirp.size) { "copies would overlap within the search window" }
        val emissions = IntArray(REPEATS) { lead + it * spacing }
        val stimulus = FloatArray(emissions.last() + chirp.size)
        for (e in emissions) chirp.copyInto(stimulus, e)
        val capture = emissions.last() + maxLag + chirp.size
        return Plan(sampleRate, chirp, stimulus, emissions, capture, maxLag)
    }

    fun estimate(capture: FloatArray, plan: Plan): Result {
        require(capture.size >= plan.captureFrames) { "capture too short: ${capture.size} < ${plan.captureFrames}" }
        val lags = ArrayList<Int>()
        var worstRatio = Double.POSITIVE_INFINITY
        for (e in plan.emissions) {
            val (lag, ratio) = findChirp(capture, e, plan.chirp, plan.maxLagFrames)
            worstRatio = minOf(worstRatio, ratio)
            if (ratio >= MIN_PEAK_TO_MEDIAN) lags += lag
        }
        // Need a majority of copies to be clearly heard.
        if (lags.size * 2 <= plan.emissions.size) return Result.NotHeard(worstRatio)
        val sorted = lags.sorted()
        if (sorted.last() - sorted.first() > MAX_SPREAD_S * plan.sampleRate) {
            return Result.Inconsistent(lags, plan.sampleRate)
        }
        return Result.Measured(sorted[sorted.size / 2], plan.sampleRate, lags, worstRatio)
    }

    /**
     * Cross-correlates [chirp] against capture[start, start + maxLag + chirp.size) for lags
     * 0..maxLag. Returns the lag of the largest |r| and how far it stands above the median |r|.
     */
    private fun findChirp(capture: FloatArray, start: Int, chirp: FloatArray, maxLag: Int): Pair<Int, Double> {
        val segLen = maxLag + chirp.size
        val n = Integer.highestOneBit(segLen - 1) shl 1 // ≥ segLen, so lags 0..maxLag don't wrap
        val fft = Fft(n)
        val aRe = DoubleArray(n)
        val aIm = DoubleArray(n)
        val bRe = DoubleArray(n)
        val bIm = DoubleArray(n)
        for (i in chirp.indices) aRe[i] = chirp[i].toDouble()
        for (i in 0 until segLen) bRe[i] = capture.getOrElse(start + i) { 0f }.toDouble()
        fft.forward(aRe, aIm)
        fft.forward(bRe, bIm)
        // r(τ) = Σ a[j]·b[j+τ]  ⇔  R = conj(A)·B
        for (k in 0 until n) {
            val re = aRe[k] * bRe[k] + aIm[k] * bIm[k]
            val im = aRe[k] * bIm[k] - aIm[k] * bRe[k]
            bRe[k] = re
            bIm[k] = im
        }
        fft.inverse(bRe, bIm)
        val mags = DoubleArray(maxLag + 1) { abs(bRe[it]) }
        var best = 0
        for (i in mags.indices) if (mags[i] > mags[best]) best = i
        val median = mags.sortedArray()[mags.size / 2]
        val ratio = if (median > 0) mags[best] / median else if (mags[best] > 0) Double.POSITIVE_INFINITY else 0.0
        return best to ratio
    }
}
