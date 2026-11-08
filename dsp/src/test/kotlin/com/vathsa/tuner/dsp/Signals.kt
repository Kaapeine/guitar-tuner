package com.vathsa.tuner.dsp

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic test signals. */
object Signals {
    /** Sum of harmonics k·f with amplitudes amps[k-1], dropping any above Nyquist. */
    fun harmonics(
        freq: Double,
        sampleRate: Int,
        length: Int,
        amps: List<Double>,
        random: Random? = null,
        decayPerSecond: Double = 0.0,
    ): FloatArray {
        val phases = amps.indices.map { random?.nextDouble(0.0, 2 * PI) ?: 0.0 }
        return FloatArray(length) { i ->
            val t = i.toDouble() / sampleRate
            var v = 0.0
            for ((k0, a) in amps.withIndex()) {
                val f = freq * (k0 + 1)
                if (f >= sampleRate / 2.0) break
                v += a * sin(2 * PI * f * t + phases[k0])
            }
            (v * exp(-decayPerSecond * t) * 0.3).toFloat()
        }
    }

    fun sine(freq: Double, sampleRate: Int, length: Int) =
        harmonics(freq, sampleRate, length, listOf(1.0))

    /** Band-limited sawtooth: all harmonics at 1/k. */
    fun sawtooth(freq: Double, sampleRate: Int, length: Int) =
        harmonics(freq, sampleRate, length, (1..40).map { 1.0 / it })

    /**
     * Plucked-string-ish: fundamental weaker than the 2nd harmonic (common on guitar
     * pickups and phone mics), random phases, decaying. Classic octave-error trap.
     */
    fun guitarLike(freq: Double, sampleRate: Int, length: Int, seed: Int = 1) =
        harmonics(
            freq, sampleRate, length,
            amps = listOf(0.35, 1.0, 0.7, 0.5, 0.35, 0.25, 0.15, 0.1, 0.06, 0.04),
            random = Random(seed),
            decayPerSecond = 3.0,
        )

    fun whiteNoise(length: Int, seed: Int = 7): FloatArray {
        val r = Random(seed)
        return FloatArray(length) { (r.nextDouble(-1.0, 1.0) * 0.3).toFloat() }
    }

    fun addNoise(signal: FloatArray, snrDb: Double, seed: Int = 42): FloatArray {
        val signalPower = signal.sumOf { it.toDouble() * it } / signal.size
        val noiseRms = sqrt(signalPower / 10.0.pow(snrDb / 10))
        val r = Random(seed)
        // Uniform(-a, a) has RMS a/√3.
        val a = noiseRms * sqrt(3.0)
        return FloatArray(signal.size) { (signal[it] + r.nextDouble(-a, a)).toFloat() }
    }
}
