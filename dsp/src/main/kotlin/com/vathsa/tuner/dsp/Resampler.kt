package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming band-limited sample-rate converter for interleaved audio, used offline (decoding
 * songs to the engine's rate), so it favours quality over speed.
 *
 * Rational polyphase: with L/M = outRate/inRate in lowest terms, output frame n sits at input
 * time τ = n·M/L = i + p/L (i = ⌊n·M/L⌋, phase p = n·M mod L). It's computed as
 *
 *   y[n] = Σ_{j=−H+1..H} x[i+j] · k(p/L − j)
 *
 * where k is a windowed sinc (Kaiser window, β = [BETA]) with [halfTaps] = H zero crossings per
 * side. The L phases of k are tabulated exactly, so there's no interpolation error. The sinc's
 * cutoff is [CUTOFF] × the lower Nyquist frequency, so when downsampling it also removes what
 * would alias. Each phase is normalised to sum to 1, so DC passes unchanged.
 *
 * The kernel is centred on τ, so there's no delay: output frame n lines up with input time
 * n·inRate/outRate. Feed input with [process]; [flush] emits the tail. Total output is
 * ⌈inputFrames·L/M⌉ frames. Equal rates pass straight through, untouched.
 */
class Resampler(
    val inRate: Int,
    val outRate: Int,
    val channels: Int,
    val halfTaps: Int = 32,
) {
    private val l: Int
    private val m: Int
    private val taps = 2 * halfTaps
    private val passThrough = inRate == outRate

    /** table[p·taps + (j + H − 1)] = k(p/L − j), for j = −H+1..H. */
    private val table: FloatArray

    init {
        require(inRate > 0 && outRate > 0 && channels > 0)
        val g = gcd(inRate, outRate)
        l = outRate / g
        m = inRate / g
        require(l <= MAX_PHASES) { "rate ratio $outRate/$inRate needs $l phases (max $MAX_PHASES)" }
        // Cutoff as a fraction of the *input* sample rate.
        val fc = CUTOFF * 0.5 * min(1.0, l.toDouble() / m)
        table = FloatArray(l * taps)
        for (p in 0 until l) {
            var sum = 0.0
            val row = DoubleArray(taps)
            for (jj in 0 until taps) {
                val j = jj - halfTaps + 1
                val t = p.toDouble() / l - j // input samples from τ
                val sinc = if (t == 0.0) 2 * fc else sin(2 * PI * fc * t) / (PI * t)
                val w = kaiser(t / halfTaps)
                row[jj] = sinc * w
                sum += row[jj]
            }
            for (jj in 0 until taps) table[p * taps + jj] = (row[jj] / sum).toFloat()
        }
    }

    // Pending input, interleaved. pending[0] is absolute input frame `base`.
    private var pending = FloatArray(4096 * channels)
    private var pendingFrames = 0
    private var base = -(halfTaps - 1).toLong() // starts with H−1 frames of silence before 0
    private var totalIn = 0L
    private var n = 0L // next output frame
    private var out = FloatArray(4096 * channels)

    init {
        pendingFrames = halfTaps - 1 // the leading silence (array is zeroed)
    }

    /** Adds [frames] frames of [input]; calls [emit] with (buffer, frames) for output produced. */
    fun process(input: FloatArray, frames: Int, emit: (FloatArray, Int) -> Unit) {
        if (passThrough) {
            if (frames > 0) emit(input, frames)
            return
        }
        append(input, frames)
        totalIn += frames
        produce(emit, limit = Long.MAX_VALUE)
    }

    /** Emits the remaining output, padding the end with silence. Call once, at the end. */
    fun flush(emit: (FloatArray, Int) -> Unit) {
        if (passThrough) return
        append(FloatArray(halfTaps * channels), halfTaps)
        // ⌈totalIn·L/M⌉ outputs in all.
        val total = (totalIn * l + m - 1) / m
        produce(emit, limit = total)
    }

    private fun append(input: FloatArray, frames: Int) {
        val need = (pendingFrames + frames) * channels
        if (need > pending.size) pending = pending.copyOf(maxOf(need, pending.size * 2))
        input.copyInto(pending, pendingFrames * channels, 0, frames * channels)
        pendingFrames += frames
    }

    private fun produce(emit: (FloatArray, Int) -> Unit, limit: Long) {
        val outCap = out.size / channels
        var produced = 0
        val ch = channels
        while (n < limit) {
            val nm = n * m
            val i = nm / l
            val p = (nm % l).toInt()
            // Needs input frames i−H+1 .. i+H.
            val first = i - halfTaps + 1 - base
            if (first + taps > pendingFrames) break
            val row = p * taps
            for (c in 0 until ch) {
                var acc = 0f
                var idx = (first.toInt()) * ch + c
                for (jj in 0 until taps) {
                    acc += pending[idx] * table[row + jj]
                    idx += ch
                }
                out[produced * ch + c] = acc
            }
            produced++
            n++
            if (produced == outCap) {
                emit(out, produced)
                produced = 0
            }
        }
        if (produced > 0) emit(out, produced)
        // Drop input no later output can need: everything before ⌊n·M/L⌋ − H + 1.
        val keepFrom = (n * m / l) - halfTaps + 1 - base
        if (keepFrom > 0) {
            val drop = min(keepFrom, pendingFrames.toLong()).toInt()
            pending.copyInto(pending, 0, drop * ch, pendingFrames * ch)
            pendingFrames -= drop
            base += drop
        }
    }

    private companion object {
        const val CUTOFF = 0.92
        const val BETA = 9.0 // ≈ −90 dB sidelobes
        const val MAX_PHASES = 4096

        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

        /** Kaiser window on x ∈ [−1, 1]. */
        fun kaiser(x: Double): Double {
            if (abs(x) > 1) return 0.0
            return besselI0(BETA * sqrt(1 - x * x)) / besselI0(BETA)
        }

        /** Modified Bessel function of the first kind, order 0 (power series). */
        fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            val q = x * x / 4
            var k = 1
            while (term > 1e-12 * sum) {
                term *= q / (k.toDouble() * k)
                sum += term
                k++
            }
            return sum
        }
    }
}
