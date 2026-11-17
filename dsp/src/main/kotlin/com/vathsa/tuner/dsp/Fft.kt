package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * In-place iterative radix-2 FFT of size [n] (a power of two).
 *
 * Computes the same X[k] = Σ x[j]·e^(−2πi·k·j/n) as the textbook DFT in O(n log n):
 *  1. Reorder the input into bit-reversed index order. That's where the recursive
 *     even/odd split would leave each sample after log2(n) levels.
 *  2. log2(n) passes of butterflies, merging DFTs of size 1 → 2 → 4 → … → n in place:
 *     X[k] = E[k] + w·O[k],  X[k + size/2] = E[k] − w·O[k],  w = e^(−2πi·k/size).
 *
 * Twiddles and the bit-reversal table are precomputed and read-only, so one instance can be
 * shared; [forward]/[inverse] allocate nothing and overwrite the arrays you pass.
 */
class Fft(val n: Int) {
    init {
        require(n >= 1 && n and (n - 1) == 0) { "FFT size must be a power of two, got $n" }
    }

    private val levels = Integer.numberOfTrailingZeros(n)

    /** cos/sin of 2π·k/n for k < n/2. A size-`s` pass uses every (n/s)-th entry. */
    private val cosTable = DoubleArray(n / 2) { cos(2 * PI * it / n) }
    private val sinTable = DoubleArray(n / 2) { sin(2 * PI * it / n) }

    private val bitReversed = IntArray(n) { if (levels == 0) 0 else Integer.reverse(it) ushr (32 - levels) }

    /** X = DFT(x), in place. */
    fun forward(re: DoubleArray, im: DoubleArray) = transform(re, im, sign = -1.0)

    /** x = (1/n)·Σ X[k]·e^(+2πi·k·j/n), in place. */
    fun inverse(re: DoubleArray, im: DoubleArray) {
        transform(re, im, sign = 1.0)
        val scale = 1.0 / n
        for (i in 0 until n) {
            re[i] *= scale
            im[i] *= scale
        }
    }

    /** [sign] is the exponent's sign: −1 forward, +1 inverse. */
    private fun transform(re: DoubleArray, im: DoubleArray, sign: Double) {
        require(re.size >= n && im.size >= n) { "arrays must hold at least $n values" }

        for (i in 0 until n) {
            val j = bitReversed[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        var size = 2
        while (size <= n) {
            val half = size / 2
            val stride = n / size
            var start = 0
            while (start < n) {
                var t = 0
                for (j in start until start + half) {
                    val wr = cosTable[t]
                    val wi = sign * sinTable[t]
                    val l = j + half
                    // w · O[k]
                    val pr = wr * re[l] - wi * im[l]
                    val pi = wr * im[l] + wi * re[l]
                    re[l] = re[j] - pr
                    im[l] = im[j] - pi
                    re[j] += pr
                    im[j] += pi
                    t += stride
                }
                start += size
            }
            size *= 2
        }
    }
}
