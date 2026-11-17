package com.vathsa.tuner.dsp

import kotlin.math.max

/**
 * YIN's difference function in O(N log N) instead of O(window × lastTau).
 *
 * Expanding the square:
 *   d(τ) = Σ_{j<W} (x[j] − x[j+τ])²
 *        = Σ_{j<W} x[j]²  +  Σ_{j<W} x[j+τ]²  −  2·Σ_{j<W} x[j]·x[j+τ]
 *        =      E0       +       E(τ)        −        2·r(τ)
 *
 * E0 and E(τ) come from one prefix sum of x². r(τ) is the cross-correlation of
 * a = x[0, W) with b = x[0, W + lastTau), computed for every τ at once as
 * r = IFFT(conj(A) · B).
 *
 * FFT correlation is circular: index j+τ wraps mod N. With N ≥ W + lastTau, every
 * product a[j]·b[j+τ] for j < W, τ ≤ lastTau has j+τ < N, so nothing wraps.
 *
 * a and b are both real, so they share one complex FFT: z = a + i·b, then
 * A[k] = (Z[k] + conj(Z[N−k])) / 2 and B[k] = (Z[k] − conj(Z[N−k])) / 2i.
 * Two size-N transforms total (one forward, one inverse).
 *
 * Buffers are sized on the first call and reused; one instance per [Yin].
 */
class FftDifference : DifferenceFunction {
    private var len = -1
    private var fft = Fft(1)
    private var zRe = DoubleArray(0)
    private var zIm = DoubleArray(0)
    private var cRe = DoubleArray(0)
    private var cIm = DoubleArray(0)
    private var energy = DoubleArray(0)

    private fun ensureCapacity(newLen: Int) {
        if (newLen == len) return
        len = newLen
        val n = Integer.highestOneBit(newLen - 1).coerceAtLeast(1) shl 1
        fft = Fft(n)
        zRe = DoubleArray(n)
        zIm = DoubleArray(n)
        cRe = DoubleArray(n)
        cIm = DoubleArray(n)
        energy = DoubleArray(newLen + 1)
    }

    override fun compute(x: FloatArray, window: Int, lastTau: Int, out: DoubleArray) {
        val total = window + lastTau
        ensureCapacity(total)
        val n = fft.n

        // energy[i] = Σ_{j<i} x[j]²
        energy[0] = 0.0
        for (i in 0 until total) {
            val v = x[i].toDouble()
            energy[i + 1] = energy[i] + v * v
        }

        // z = a + i·b, zero-padded to n.
        for (i in 0 until n) {
            val v = if (i < total) x[i].toDouble() else 0.0
            zRe[i] = if (i < window) v else 0.0
            zIm[i] = v
        }
        fft.forward(zRe, zIm)

        // C[k] = conj(A[k]) · B[k], with A and B separated out of Z.
        for (k in 0 until n) {
            val m = (n - k) and (n - 1)
            val ar = 0.5 * (zRe[k] + zRe[m])
            val ai = 0.5 * (zIm[k] - zIm[m])
            val br = 0.5 * (zIm[k] + zIm[m])
            val bi = -0.5 * (zRe[k] - zRe[m])
            cRe[k] = ar * br + ai * bi
            cIm[k] = ar * bi - ai * br
        }
        fft.inverse(cRe, cIm)

        val e0 = energy[window]
        out[0] = 0.0
        for (tau in 1..lastTau) {
            val d = e0 + (energy[tau + window] - energy[tau]) - 2.0 * cRe[tau]
            // Rounding can leave a perfect match a hair below zero.
            out[tau] = max(0.0, d)
        }
    }
}
