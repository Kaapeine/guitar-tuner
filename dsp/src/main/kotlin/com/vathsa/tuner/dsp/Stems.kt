package com.vathsa.tuner.dsp

import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/** The parts htdemucs_6s splits a song into, in the model's output order. */
enum class Stem { Drums, Bass, Other, Vocals, Guitar, Piano }

/** The fixed shapes of the stem model (see the `model-htdemucs6s-v1` GitHub release). */
object StemModelSpec {
    const val SAMPLE_RATE = 44_100

    /** Frames of audio per run: 7.8 s. */
    const val SEGMENT = 343_980

    /** Segments start this far apart, so neighbours overlap by 25%. */
    const val HOP = SEGMENT * 3 / 4

    const val FFT_SIZE = 4096
    const val FFT_HOP = 1024
    const val BINS = FFT_SIZE / 2 + 1
    const val SPEC_FRAMES = 340

    /** Where the segment's audio starts in the inverse STFT: n/2 of centring + 1.5 hops of model padding. */
    const val TRIM = FFT_SIZE / 2 + FFT_HOP * 3 / 2

    /** How many segments cover [frames] of audio. */
    fun segments(frames: Long): Int =
        if (frames <= SEGMENT) 1 else ((frames - SEGMENT + HOP - 1) / HOP + 1).toInt()
}

/**
 * The model's last step: one stem's spectrogram (left and right) back to audio. The published
 * ONNX export does this as a brute-force DFT, a third of its running time; this uses an FFT.
 *
 * Both channels go through one complex inverse FFT: with L and R the spectra of two real
 * signals, the inverse FFT of L + iR is l + ir.
 */
class StemIstft {
    private val n = StemModelSpec.FFT_SIZE
    private val hop = StemModelSpec.FFT_HOP
    private val bins = StemModelSpec.BINS
    private val frames = StemModelSpec.SPEC_FRAMES
    private val fft = Fft(n)

    /** Periodic Hann. */
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }

    /** 1 / Σ window², per output sample: undoes the analysis and synthesis windows. */
    private val norm: FloatArray

    private val re = DoubleArray(n)
    private val im = DoubleArray(n)
    private val lRe = FloatArray(bins * frames)
    private val lIm = FloatArray(bins * frames)
    private val rRe = FloatArray(bins * frames)
    private val rIm = FloatArray(bins * frames)

    init {
        val env = FloatArray(hop * (frames - 1) + n)
        for (t in 0 until frames) for (i in 0 until n) env[t * hop + i] += window[i] * window[i]
        norm = FloatArray(StemModelSpec.SEGMENT) { 1f / env[it + StemModelSpec.TRIM] }
    }

    /**
     * Adds [stem]'s audio to [left] and [right] (SEGMENT frames each). [specRe] and [specIm]
     * are the model's outputs: [stem·2 + channel][bin][frame].
     */
    fun addTo(specRe: FloatBuffer, specIm: FloatBuffer, stem: Int, left: FloatArray, right: FloatArray) {
        val size = bins * frames
        read(specRe, stem * 2 * size, lRe)
        read(specIm, stem * 2 * size, lIm)
        read(specRe, (stem * 2 + 1) * size, rRe)
        read(specIm, (stem * 2 + 1) * size, rIm)
        val scale = sqrt(n.toDouble()) // the model's STFT is normalised by 1/√n
        for (t in 0 until frames) {
            for (k in 0 until bins) {
                val j = k * frames + t
                val edge = k == 0 || k == n / 2 // real for a real signal
                val a = lRe[j].toDouble()
                val b = if (edge) 0.0 else lIm[j].toDouble()
                val c = rRe[j].toDouble()
                val d = if (edge) 0.0 else rIm[j].toDouble()
                re[k] = a - d
                im[k] = b + c
                if (!edge) {
                    re[n - k] = a + d
                    im[n - k] = c - b
                }
            }
            fft.inverse(re, im)
            val at = t * hop - StemModelSpec.TRIM
            val from = maxOf(0, -at)
            val to = min(n, StemModelSpec.SEGMENT - at)
            for (i in from until to) {
                val o = at + i
                val g = scale * window[i] * norm[o]
                left[o] += (re[i] * g).toFloat()
                right[o] += (im[i] * g).toFloat()
            }
        }
    }

    private fun read(src: FloatBuffer, at: Int, dst: FloatArray) {
        val b = src.duplicate()
        b.position(at)
        b.get(dst)
    }
}

/**
 * Joins overlapping segments into continuous audio. Each segment fades in and out with a
 * triangle, and the sum is divided by the triangles' total, so identical overlaps join exactly.
 */
class SegmentJoiner(private val channels: Int) {
    private val size = StemModelSpec.SEGMENT
    private val sum = Array(channels) { FloatArray(size) }
    private val weight = FloatArray(size)

    private fun fade(i: Int) = min(i + 1, size - i).toFloat() / (size / 2)

    fun add(segment: Array<FloatArray>) {
        require(segment.size == channels)
        for (c in 0 until channels) {
            val s = sum[c]
            val x = segment[c]
            for (i in 0 until size) s[i] += x[i] * fade(i)
        }
        for (i in 0 until size) weight[i] += fade(i)
    }

    /** The joined value of [channel] at frame [i]; final for i < HOP, and for all i after the last segment. */
    fun value(channel: Int, i: Int): Float = sum[channel][i] / weight[i]

    /** Moves on to the next segment's start. */
    fun advance() {
        val hop = StemModelSpec.HOP
        for (s in sum) shift(s, hop)
        shift(weight, hop)
    }

    private fun shift(a: FloatArray, by: Int) {
        a.copyInto(a, 0, by, size)
        a.fill(0f, size - by, size)
    }
}
