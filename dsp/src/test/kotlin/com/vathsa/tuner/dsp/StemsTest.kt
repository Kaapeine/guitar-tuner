package com.vathsa.tuner.dsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class StemsTest {
    private val seg = StemModelSpec.SEGMENT

    /** Forward STFT laid out like the model's output for one stem, at index [stem]. */
    private fun spectrogram(x: List<(Int) -> Double>, stem: Int): Pair<FloatBuffer, FloatBuffer> {
        val n = StemModelSpec.FFT_SIZE
        val size = StemModelSpec.BINS * StemModelSpec.SPEC_FRAMES
        val outRe = FloatArray((stem + 1) * 2 * size)
        val outIm = FloatArray((stem + 1) * 2 * size)
        val fft = Fft(n)
        for (c in 0..1) for (t in 0 until StemModelSpec.SPEC_FRAMES) {
            val re = DoubleArray(n) {
                val w = 0.5 - 0.5 * cos(2 * PI * it / n)
                w * x[c](t * StemModelSpec.FFT_HOP + it - StemModelSpec.TRIM)
            }
            val im = DoubleArray(n)
            fft.forward(re, im)
            for (k in 0 until StemModelSpec.BINS) {
                val j = ((stem * 2 + c) * StemModelSpec.BINS + k) * StemModelSpec.SPEC_FRAMES + t
                outRe[j] = (re[k] / sqrt(n.toDouble())).toFloat()
                outIm[j] = (im[k] / sqrt(n.toDouble())).toFloat()
            }
        }
        return FloatBuffer.wrap(outRe) to FloatBuffer.wrap(outIm)
    }

    @Test
    fun `inverse STFT recovers both channels, edges included, and adds to what's there`() {
        val l = { i: Int -> 0.5 * sin(0.031 * i) + 0.2 }
        val r = { i: Int -> 0.3 * cos(0.47 * i) + 0.1 * sin(0.0021 * i) }
        val (re, im) = spectrogram(listOf(l, r), stem = 1)
        val left = FloatArray(seg) { 1f }
        val right = FloatArray(seg)
        StemIstft().addTo(re, im, 1, left, right)
        for (i in 0 until seg) {
            assertEquals(1 + l(i), left[i].toDouble(), 1e-4, "left $i")
            assertEquals(r(i), right[i].toDouble(), 1e-4, "right $i")
        }
    }

    @Test
    fun `segments cover the audio exactly`() {
        for (frames in listOf(1L, seg - 1L, seg.toLong(), seg + 1L, seg + StemModelSpec.HOP.toLong(), seg + StemModelSpec.HOP + 1L, 20_811_200L)) {
            val n = StemModelSpec.segments(frames)
            fun end(k: Int) = (k - 1).toLong() * StemModelSpec.HOP + seg
            assertTrue(end(n) >= frames, "$n segments reach $frames")
            assertTrue(n == 1 || end(n - 1) < frames, "${n - 1} segments wouldn't do for $frames")
        }
    }

    private fun join(total: Int, resumeAt: Int = 0): FloatArray {
        val x = { i: Long -> sin(0.01 * i).toFloat() }
        val out = FloatArray(total)
        val joiner = SegmentJoiner(1)
        val n = StemModelSpec.segments(total.toLong())
        fun segment(k: Int) = arrayOf(FloatArray(seg) { x(k.toLong() * StemModelSpec.HOP + it) })
        if (resumeAt > 0) {
            // Resuming: the previous segment's tail is all that's needed.
            joiner.add(segment(resumeAt - 1))
            joiner.advance()
        }
        for (k in resumeAt until n) {
            joiner.add(segment(k))
            val start = k * StemModelSpec.HOP
            val m = if (k == n - 1) total - start else StemModelSpec.HOP
            for (i in 0 until m) out[start + i] = joiner.value(0, i)
            joiner.advance()
        }
        return out
    }

    @Test
    fun `matching segments join seamlessly`() {
        val out = join(900_000)
        for (i in out.indices) assertTrue(abs(out[i] - sin(0.01 * i)) < 1e-4, "frame $i: ${out[i]}")
    }

    @Test
    fun `resuming gives the same audio as running straight through`() {
        val whole = join(900_000)
        val resumed = join(900_000, resumeAt = 2)
        for (i in 2 * StemModelSpec.HOP until whole.size) assertEquals(whole[i], resumed[i], 0f, "frame $i")
    }
}
