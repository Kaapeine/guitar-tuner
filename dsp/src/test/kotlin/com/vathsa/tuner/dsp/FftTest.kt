package com.vathsa.tuner.dsp

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FftTest {
    @Test
    fun matchesNaiveDft() {
        val r = Random(5)
        for (n in listOf(1, 2, 4, 8, 16, 64, 256, 1024)) {
            val re = DoubleArray(n) { r.nextDouble(-1.0, 1.0) }
            val im = DoubleArray(n) { r.nextDouble(-1.0, 1.0) }
            val expRe = DoubleArray(n)
            val expIm = DoubleArray(n)
            NaiveDft.forward(re, im, expRe, expIm)

            Fft(n).forward(re, im) // in place
            // Errors grow ~log n; scale the tolerance with the size of the values (~√n).
            val eps = 1e-12 * n
            for (k in 0 until n) {
                assertEquals(expRe[k], re[k], eps, "n=$n re[$k]")
                assertEquals(expIm[k], im[k], eps, "n=$n im[$k]")
            }
        }
    }

    @Test
    fun inverseMatchesNaiveAndRoundTrips() {
        val r = Random(9)
        for (n in listOf(1, 2, 32, 4096)) {
            val re = DoubleArray(n) { r.nextDouble(-1.0, 1.0) }
            val im = DoubleArray(n) { r.nextDouble(-1.0, 1.0) }
            val origRe = re.copyOf()
            val origIm = im.copyOf()
            val fft = Fft(n)
            fft.forward(re, im)
            if (n <= 32) {
                val expRe = DoubleArray(n)
                val expIm = DoubleArray(n)
                NaiveDft.inverse(re, im, expRe, expIm)
                val gotRe = re.copyOf()
                val gotIm = im.copyOf()
                fft.inverse(gotRe, gotIm)
                for (i in 0 until n) {
                    assertEquals(expRe[i], gotRe[i], 1e-12, "n=$n inverse re[$i]")
                    assertEquals(expIm[i], gotIm[i], 1e-12, "n=$n inverse im[$i]")
                }
            }
            fft.inverse(re, im)
            for (i in 0 until n) {
                assertEquals(origRe[i], re[i], 1e-12, "n=$n round trip re[$i]")
                assertEquals(origIm[i], im[i], 1e-12, "n=$n round trip im[$i]")
            }
        }
    }

    @Test
    fun rejectsNonPowerOfTwo() {
        for (n in listOf(0, 3, 12, 1000)) assertFailsWith<IllegalArgumentException> { Fft(n) }
    }
}

class FftDifferenceTest : DifferenceFunctionContract() {
    override fun create() = FftDifference()
}
