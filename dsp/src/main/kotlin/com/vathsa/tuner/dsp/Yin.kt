package com.vathsa.tuner.dsp

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * YIN pitch detector (de Cheveigné & Kawahara, 2002).
 *
 * Steps, per the paper:
 *  1. Difference function   d(τ) = Σ (x[j] − x[j+τ])²
 *  2. Cumulative mean normalized difference  d'(τ) = d(τ) · τ / Σ_{k=1..τ} d(k)
 *  3. Absolute threshold: first τ where d'(τ) < threshold, then walk down to its local minimum
 *  4. Parabolic interpolation around that minimum for sub-sample precision
 *
 * Only lags for [minFrequencyHz]..[maxFrequencyHz] are searched, which keeps it cheap
 * and rules out impossible answers for a guitar.
 *
 * Not thread-safe: reuses internal buffers to avoid per-frame allocation.
 */
class Yin(
    override val sampleRate: Int,
    override val frameSize: Int,
    private val threshold: Double = 0.12,
    /** When nothing is under [threshold], accept the deepest dip if it's under this. */
    private val fallbackThreshold: Double = 0.2,
    minFrequencyHz: Double = 50.0,
    maxFrequencyHz: Double = 1400.0,
    /**
     * Switch down an octave when the dip at 2τ is at most this fraction of the dip at τ.
     * 0 disables the check. Tuned on device recordings (see RecordedClipsTest): real low-D
     * frames sit at ~0.06, real D3 at ≥0.66; 0.5 started pulling B3 down an octave.
     */
    private val octaveRatio: Double = 0.3,
    /** Below this, a dip is "basically perfect" and the octave check is skipped. */
    private val octaveMinDepth: Double = 0.005,
    /**
     * Never switch down an octave to a pitch below this. No 6-string guitar preset goes
     * below C2 (65 Hz), and a real A2 tone through a speaker and room was seen to fool the
     * check into A1 (55 Hz). Revisit for bass support.
     */
    private val octaveDownMinHz: Double = 60.0,
) : PitchDetector {

    private val minTau = max(2, floor(sampleRate / maxFrequencyHz).toInt())
    private val maxTau = ceil(sampleRate / minFrequencyHz).toInt()

    // d'(τ) is needed up to maxTau + 1 for the parabolic fit at maxTau.
    private val lastTau = maxTau + 1

    // Every lag is compared over the same window length, so d(τ) values are comparable.
    private val window = frameSize - lastTau

    private val diff = DoubleArray(lastTau + 1)
    private val cmnd = DoubleArray(lastTau + 1)

    init {
        require(minFrequencyHz < maxFrequencyHz) { "minFrequencyHz must be < maxFrequencyHz" }
        require(window >= maxTau) {
            "frameSize $frameSize too small for ${minFrequencyHz}Hz at ${sampleRate}Hz; " +
                "need at least ${2 * maxTau + 1} samples"
        }
    }

    override fun detect(frame: FloatArray): PitchResult? {
        require(frame.size >= frameSize) { "frame has ${frame.size} samples, need $frameSize" }

        differenceFunction(frame)
        cumulativeMeanNormalize()

        val firstTau = absoluteThreshold() ?: fallbackMinimum() ?: return null

        // A minimum sitting on the edge of the search range means the real dip is
        // outside it; reporting the edge would be a made-up pitch.
        if (isEdge(firstTau)) return null
        val tau = preferLongerPeriod(firstTau)
        if (isEdge(tau)) return null

        val refinedTau = parabolicInterpolation(tau)
        return PitchResult(
            frequencyHz = sampleRate / refinedTau,
            confidence = (1.0 - cmnd[tau]).coerceIn(0.0, 1.0),
        )
    }

    private fun differenceFunction(x: FloatArray) {
        diff[0] = 0.0
        for (tau in 1..lastTau) {
            var sum = 0.0
            for (j in 0 until window) {
                val delta = (x[j] - x[j + tau]).toDouble()
                sum += delta * delta
            }
            diff[tau] = sum
        }
    }

    private fun cumulativeMeanNormalize() {
        cmnd[0] = 1.0
        var runningSum = 0.0
        for (tau in 1..lastTau) {
            runningSum += diff[tau]
            cmnd[tau] = if (runningSum > 0.0) diff[tau] * tau / runningSum else 1.0
        }
    }

    private fun absoluteThreshold(): Int? {
        var tau = minTau
        while (tau <= maxTau) {
            if (cmnd[tau] < threshold) {
                // Walk down into the dip so we land on its minimum, not its edge.
                while (tau + 1 <= maxTau && cmnd[tau + 1] < cmnd[tau]) tau++
                return tau
            }
            tau++
        }
        return null
    }

    /**
     * Octave-error guard. When the fundamental is weak (low strings through a phone mic),
     * the signal almost repeats every half period, so YIN's first dip is one octave up.
     * If there's a clearly deeper dip at twice the lag, the true period is that one.
     *
     * "Clearly" = at most [octaveRatio] × as deep. A ratio, not a difference: with weak odd
     * harmonics both dips are tiny in absolute terms, but the true one is still several
     * times deeper. For a genuinely higher note the two dips are about equal, so it stays put.
     */
    private fun preferLongerPeriod(tau: Int): Int {
        if (octaveRatio <= 0.0) return tau
        var best = tau
        while (true) {
            // Near zero, dip depths are dominated by where the true period falls between
            // integer lags, so their ratio means nothing. A clean, unambiguous tone lands here.
            val bestDepth = dipDepth(best)
            if (bestDepth < octaveMinDepth) break

            val target = best * 2
            if (sampleRate.toDouble() / target < octaveDownMinHz) break
            val lo = (target * 0.97).toInt()
            val hi = ceil(target * 1.03).toInt()
            // The whole window must be inside the search range. A window cut off at the edge
            // only sees the slope down toward a dip it can't reach, which looks like a dip.
            if (hi > maxTau - 1) break
            var m = lo
            for (t in lo..hi) if (cmnd[t] < cmnd[m]) m = t
            if (cmnd[m] < threshold && dipDepth(m) <= bestDepth * octaveRatio) best = m else break
        }
        return best
    }

    /**
     * YIN's step-4 fallback: no dip under [threshold], so take the deepest one if it's
     * still reasonably deep. On device this rescues plucked low strings whose dip briefly
     * sits at 0.12–0.15 just after the attack; pure noise sits around 0.9.
     */
    private fun fallbackMinimum(): Int? {
        var best = minTau
        for (t in minTau..maxTau) if (cmnd[t] < cmnd[best]) best = t
        return best.takeIf { cmnd[it] < fallbackThreshold }
    }

    private fun isEdge(tau: Int) = tau <= minTau || tau >= maxTau

    /** Minimum of the parabola through cmnd[τ-1..τ+1]: the dip's depth between samples. */
    private fun dipDepth(tau: Int): Double {
        if (tau <= 0 || tau >= lastTau) return cmnd[tau]
        val s0 = cmnd[tau - 1]
        val s1 = cmnd[tau]
        val s2 = cmnd[tau + 1]
        val denom = s0 - 2 * s1 + s2
        if (denom <= 0.0) return s1
        return max(0.0, s1 - (s0 - s2) * (s0 - s2) / (8 * denom))
    }

    private fun parabolicInterpolation(tau: Int): Double {
        if (tau <= 0 || tau >= lastTau) return tau.toDouble()
        val s0 = cmnd[tau - 1]
        val s1 = cmnd[tau]
        val s2 = cmnd[tau + 1]
        val denom = s0 - 2 * s1 + s2
        if (denom == 0.0) return tau.toDouble()
        val shift = 0.5 * (s0 - s2) / denom
        return tau + min(0.5, max(-0.5, shift))
    }
}
