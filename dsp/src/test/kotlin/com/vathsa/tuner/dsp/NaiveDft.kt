package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The DFT straight from its definition: O(N²), any N. Too slow to ship; it's the
 * reference the real FFT gets tested against. Lives in test sources for that reason.
 *
 * Complex numbers are stored as two arrays: real parts in `re`, imaginary parts in `im`.
 */
object NaiveDft {
    /**
     * X[k] = Σ_{n=0}^{N-1} x[n] · e^(−2πi·k·n/N)   for k = 0..N-1
     *
     * Reads (re, im), writes (outRe, outIm). Must not modify the inputs.
     */
    fun forward(re: DoubleArray, im: DoubleArray, outRe: DoubleArray, outIm: DoubleArray) =
        transform(re, im, outRe, outIm, sign = -1.0)

    /**
     * x[n] = (1/N) · Σ_{k=0}^{N-1} X[k] · e^(+2πi·k·n/N)   for n = 0..N-1
     *
     * Same as [forward] except the sign of the exponent and the 1/N.
     */
    fun inverse(re: DoubleArray, im: DoubleArray, outRe: DoubleArray, outIm: DoubleArray) {
        transform(re, im, outRe, outIm, sign = 1.0)
        val n = re.size
        for (i in 0 until n) {
            outRe[i] /= n
            outIm[i] /= n
        }
    }

    private fun transform(re: DoubleArray, im: DoubleArray, outRe: DoubleArray, outIm: DoubleArray, sign: Double) {
        val n = re.size
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (j in 0 until n) {
                // e^(sign·i·θ) = cos θ + sign·i·sin θ, θ = 2π·k·j/n. Reduce k·j mod n first so θ
                // stays small and accurate.
                val theta = 2 * PI * ((k.toLong() * j) % n) / n
                val c = cos(theta)
                val s = sign * sin(theta)
                // (re + i·im)(c + i·s)
                sr += re[j] * c - im[j] * s
                si += re[j] * s + im[j] * c
            }
            outRe[k] = sr
            outIm[k] = si
        }
    }
}
