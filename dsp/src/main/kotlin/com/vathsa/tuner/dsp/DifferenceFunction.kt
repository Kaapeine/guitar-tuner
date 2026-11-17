package com.vathsa.tuner.dsp

/**
 * Step 1 of YIN, the expensive part: for every lag τ, how much the signal differs from
 * itself shifted by τ. Pulled out of [Yin] so faster implementations (FFT, native SIMD)
 * can be swapped in while the rest of the algorithm stays shared.
 *
 * Implementations may keep scratch buffers, so they're not thread-safe, and one instance
 * should serve one [Yin].
 */
interface DifferenceFunction {
    /**
     * Fill `out[τ] = Σ_{j=0}^{window-1} (x[j] − x[j+τ])²` for τ in 1..[lastTau], and `out[0] = 0`.
     *
     * Only `x[0 until window + lastTau]` may be read; [x] can be longer than that.
     * [out] has at least `lastTau + 1` elements.
     */
    fun compute(x: FloatArray, window: Int, lastTau: Int, out: DoubleArray)
}

/** The textbook double loop: O(window × lastTau). The reference every other version is checked against. */
object DirectDifference : DifferenceFunction {
    override fun compute(x: FloatArray, window: Int, lastTau: Int, out: DoubleArray) {
        out[0] = 0.0
        for (tau in 1..lastTau) {
            var sum = 0.0
            for (j in 0 until window) {
                // Subtract in double: a float subtraction rounds each delta to ~6e-8 relative.
                val delta = x[j].toDouble() - x[j + tau]
                sum += delta * delta
            }
            out[tau] = sum
        }
    }
}
