package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ResamplerTest {
    /** Runs [input] (interleaved) through in uneven chunks, to exercise the streaming. */
    private fun run(r: Resampler, input: FloatArray): FloatArray {
        val out = ArrayList<Float>()
        val collect = { b: FloatArray, f: Int -> for (i in 0 until f * r.channels) out += b[i] }
        val frames = input.size / r.channels
        var pos = 0
        var chunk = 1
        while (pos < frames) {
            val n = minOf(chunk, frames - pos)
            r.process(input.copyOfRange(pos * r.channels, (pos + n) * r.channels), n, collect)
            pos += n
            chunk = chunk * 3 + 7 // 1, 10, 37, 118, … uneven sizes
            if (chunk > 5000) chunk = 3
        }
        r.flush(collect)
        return out.toFloatArray()
    }

    private fun sine(freq: Double, rate: Int, frames: Int, channels: Int = 1) =
        FloatArray(frames * channels) { k -> (0.5 * sin(2 * PI * freq * (k / channels) / rate)).toFloat() }

    @Test
    fun lengthIsCeilOfRatio() {
        for ((inR, outR) in listOf(44_100 to 48_000, 48_000 to 44_100, 22_050 to 48_000, 48_000 to 48_000)) {
            val frames = 12_345
            val out = run(Resampler(inR, outR, 2), FloatArray(frames * 2))
            val expected = (frames.toLong() * outR + inR - 1) / inR
            assertEquals(expected.toInt(), out.size / 2, "$inR→$outR")
        }
    }

    @Test
    fun sameRateIsIdentity() {
        val x = sine(1234.0, 48_000, 5_000, 2)
        val y = run(Resampler(48_000, 48_000, 2), x)
        for (i in x.indices) assertEquals(x[i], y[i], 1e-6f)
    }

    @Test
    fun upsampledSineIsClean() {
        // 1 kHz at 44.1 kHz → 48 kHz: compare to the ideal sine at 48 kHz, away from the edges.
        val inR = 44_100
        val outR = 48_000
        val y = run(Resampler(inR, outR, 1), sine(1000.0, inR, 44_100))
        val ideal = sine(1000.0, outR, y.size)
        var err = 0.0
        var sig = 0.0
        for (i in 1000 until y.size - 1000) {
            val e = (y[i] - ideal[i]).toDouble()
            err += e * e
            sig += ideal[i].toDouble() * ideal[i]
        }
        val snrDb = 10 * log10(sig / err)
        assertTrue(snrDb > 80, "SNR $snrDb dB")
    }

    @Test
    fun channelsStayApart() {
        // Left a sine, right silent: nothing must leak across.
        val frames = 4_000
        val x = FloatArray(frames * 2) { k -> if (k % 2 == 0) (0.5 * sin(2 * PI * 440 * (k / 2) / 44_100.0)).toFloat() else 0f }
        val y = run(Resampler(44_100, 48_000, 2), x)
        var right = 0f
        for (i in 1 until y.size step 2) right = max(right, abs(y[i]))
        assertEquals(0f, right)
    }

    @Test
    fun dcPassesUnchanged() {
        val y = run(Resampler(44_100, 48_000, 1), FloatArray(10_000) { 0.25f })
        for (i in 100 until y.size - 100) assertEquals(0.25f, y[i], 1e-5f)
    }

    @Test
    fun downsamplingRemovesWhatWouldAlias() {
        // 15 kHz is above 22.05 kHz's Nyquist (11.025 kHz): it must be filtered, not folded to 7.05 kHz.
        val y = run(Resampler(48_000, 22_050, 1), sine(15_000.0, 48_000, 48_000))
        var rms = 0.0
        for (i in 500 until y.size - 500) rms += y[i].toDouble() * y[i]
        rms = sqrt(rms / (y.size - 1000))
        val db = 20 * log10(rms / (0.5 / sqrt(2.0)))
        assertTrue(db < -60, "leak $db dB")
    }
}
