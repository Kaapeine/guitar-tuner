package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class NaiveDftTest {
    private val eps = 1e-9

    private class Spectrum(val re: DoubleArray, val im: DoubleArray)

    private fun dft(re: DoubleArray, im: DoubleArray = DoubleArray(re.size)): Spectrum {
        val outRe = DoubleArray(re.size)
        val outIm = DoubleArray(re.size)
        NaiveDft.forward(re, im, outRe, outIm)
        return Spectrum(outRe, outIm)
    }

    private fun assertBin(s: Spectrum, k: Int, re: Double, im: Double) {
        assertEquals(re, s.re[k], eps, "re[$k]")
        assertEquals(im, s.im[k], eps, "im[$k]")
    }

    @Test
    fun workedExample() {
        // One cosine cycle over 4 samples: energy in bin 1 and its mirror, bin 3.
        val s = dft(doubleArrayOf(1.0, 0.0, -1.0, 0.0))
        assertBin(s, 0, 0.0, 0.0)
        assertBin(s, 1, 2.0, 0.0)
        assertBin(s, 2, 0.0, 0.0)
        assertBin(s, 3, 2.0, 0.0)
    }

    @Test
    fun impulseHasEveryFrequencyEqually() {
        val x = DoubleArray(16).also { it[0] = 1.0 }
        val s = dft(x)
        for (k in 0 until 16) assertBin(s, k, 1.0, 0.0)
    }

    @Test
    fun constantIsAllInBinZero() {
        val s = dft(DoubleArray(16) { 1.0 })
        assertBin(s, 0, 16.0, 0.0)
        for (k in 1 until 16) assertBin(s, k, 0.0, 0.0)
    }

    @Test
    fun cosineLandsInItsBin() {
        val n = 32
        val k0 = 5
        val s = dft(DoubleArray(n) { cos(2 * PI * k0 * it / n) })
        for (k in 0 until n) {
            val expected = if (k == k0 || k == n - k0) n / 2.0 else 0.0
            assertBin(s, k, expected, 0.0)
        }
    }

    @Test
    fun sineLandsInItsBinWithImaginaryPart() {
        // sin = (e^{iθ} − e^{−iθ}) / 2i, so it shows up as −i·N/2 at k0 and +i·N/2 at N−k0.
        val n = 32
        val k0 = 3
        val s = dft(DoubleArray(n) { sin(2 * PI * k0 * it / n) })
        for (k in 0 until n) {
            val expected = when (k) {
                k0 -> -n / 2.0
                n - k0 -> n / 2.0
                else -> 0.0
            }
            assertBin(s, k, 0.0, expected)
        }
    }

    @Test
    fun inverseUndoesForward() {
        val r = Random(1)
        for (n in listOf(1, 2, 12, 16, 64)) { // the DFT works for any N, not just powers of 2
            val re = DoubleArray(n) { r.nextDouble(-1.0, 1.0) }
            val im = DoubleArray(n) { r.nextDouble(-1.0, 1.0) }
            val s = dft(re, im)
            val backRe = DoubleArray(n)
            val backIm = DoubleArray(n)
            NaiveDft.inverse(s.re, s.im, backRe, backIm)
            for (i in 0 until n) {
                assertEquals(re[i], backRe[i], eps, "n=$n re[$i]")
                assertEquals(im[i], backIm[i], eps, "n=$n im[$i]")
            }
        }
    }

    @Test
    fun inputsAreNotModified() {
        val re = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        val im = doubleArrayOf(0.5, 0.0, -0.5, 0.0)
        dft(re, im)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), re.toList())
        assertEquals(listOf(0.5, 0.0, -0.5, 0.0), im.toList())
    }
}
