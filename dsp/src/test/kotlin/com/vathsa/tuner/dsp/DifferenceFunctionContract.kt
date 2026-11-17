package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Checks a [DifferenceFunction] against [DirectDifference]. To test a new implementation,
 * subclass this and override [create] (and [tolerance] if it's less precise than doubles).
 */
abstract class DifferenceFunctionContract {
    abstract fun create(): DifferenceFunction

    /**
     * Max allowed |actual − expected|, as a fraction of the mean of d(1..lastTau).
     * Since d'(τ) ≈ d(τ) / mean(d), this is roughly the error in d' units. For scale:
     * YIN's threshold is 0.12 and the octave guard looks at depths down to 0.005.
     */
    open val tolerance: Double = 1e-9

    /** The (window, lastTau) Yin uses for [sampleRate] and [frameSize] with default 50 Hz floor. */
    private fun shape(sampleRate: Int, frameSize: Int): Pair<Int, Int> {
        val lastTau = ceil(sampleRate / 50.0).toInt() + 1
        return (frameSize - lastTau) to lastTau
    }

    private fun signals(sampleRate: Int, n: Int): Map<String, FloatArray> = buildMap {
        for (f in listOf(82.41, 110.0, 196.0, 329.63, 1000.0)) {
            put("sine $f", Signals.sine(f, sampleRate, n))
            put("guitarLike $f", Signals.guitarLike(f, sampleRate, n))
        }
        put("sawtooth 146.83", Signals.sawtooth(146.83, sampleRate, n))
        put("noise", Signals.whiteNoise(n))
        put("noisy guitar 82.41", Signals.addNoise(Signals.guitarLike(82.41, sampleRate, n), snrDb = 10.0))
        // Large values + DC offset: worst case for methods that subtract big sums.
        val loud = Signals.sine(110.0, sampleRate, n)
        put("loud + DC", FloatArray(n) { 0.5f + 1.6f * loud[it] })
        put("tiny", FloatArray(n) { loud[it] * 1e-4f })
        put("impulse", FloatArray(n).also { it[n / 3] = 1f })
    }

    private fun assertMatches(name: String, x: FloatArray, window: Int, lastTau: Int, impl: DifferenceFunction) {
        val expected = DoubleArray(lastTau + 1)
        DirectDifference.compute(x, window, lastTau, expected)
        // Pre-fill with junk to catch slots the implementation forgets to write.
        val actual = DoubleArray(lastTau + 1) { Double.NaN }
        impl.compute(x, window, lastTau, actual)

        assertEquals(0.0, actual[0], "$name: out[0]")
        val mean = (1..lastTau).sumOf { expected[it] } / lastTau
        val allowed = tolerance * mean
        var worst = 0.0
        var worstTau = -1
        for (tau in 1..lastTau) {
            val err = abs(actual[tau] - expected[tau])
            if (!(err <= worst)) { worst = err; worstTau = tau } // NaN-safe
        }
        if (!(worst <= allowed)) {
            fail(
                "$name: worst error at τ=$worstTau: expected ${expected[worstTau]}, got ${actual[worstTau]} " +
                    "(error ${"%.3g".format(worst / mean)} × mean, tolerance $tolerance)",
            )
        }
    }

    @Test
    fun matchesDirectAt48k() {
        val (window, lastTau) = shape(48_000, 4096)
        val impl = create()
        for ((name, x) in signals(48_000, 4096)) assertMatches(name, x, window, lastTau, impl)
    }

    @Test
    fun matchesDirectAt44k() {
        val (window, lastTau) = shape(44_100, 4096)
        val impl = create()
        for ((name, x) in signals(44_100, 4096)) assertMatches(name, x, window, lastTau, impl)
    }

    @Test
    fun matchesDirectForSmallerFrame() {
        val (window, lastTau) = shape(48_000, 2048)
        val impl = create()
        for ((name, x) in signals(48_000, 2048)) assertMatches(name, x, window, lastTau, impl)
    }

    @Test
    fun silenceIsAllZero() {
        val (window, lastTau) = shape(48_000, 4096)
        val out = DoubleArray(lastTau + 1) { Double.NaN }
        create().compute(FloatArray(4096), window, lastTau, out)
        for (tau in 0..lastTau) assertEquals(0.0, out[tau], 1e-12, "τ=$tau")
    }

    @Test
    fun ignoresSamplesPastTheFrame() {
        // Yin only promises x has *at least* frameSize samples. Anything after must not matter.
        val (window, lastTau) = shape(48_000, 4096)
        val x = Signals.guitarLike(110.0, 48_000, 4096)
        val padded = x.copyOf(6000).also { for (i in 4096 until 6000) it[i] = if (i % 2 == 0) 1f else -1f }
        assertMatches("trailing junk", padded, window, lastTau, create())
    }

    @Test
    fun noStateLeaksBetweenCalls() {
        val (window, lastTau) = shape(48_000, 4096)
        val impl = create()
        assertMatches("first", Signals.sawtooth(196.0, 48_000, 4096), window, lastTau, impl)
        assertMatches("second", Signals.sine(82.41, 48_000, 4096), window, lastTau, impl)
        assertMatches("third", Signals.whiteNoise(4096, seed = 3), window, lastTau, impl)
    }

    @Test
    fun yinGivesTheSamePitches() {
        val reference = Yin(48_000, 4096, difference = DirectDifference)
        val yin = Yin(48_000, 4096, difference = create())
        for (f in listOf(82.41, 110.0, 146.83, 196.0, 246.94, 329.63, 440.0, 1000.0)) {
            for (seed in 1..3) {
                val x = Signals.guitarLike(f, 48_000, 4096, seed)
                val expected = assertNotNull(reference.detect(x)).frequencyHz
                val actual = assertNotNull(yin.detect(x), "no pitch for $f Hz seed $seed").frequencyHz
                assertTrue(abs(cents(actual, expected)) < 0.01, "$f Hz seed $seed: $actual vs $expected")
            }
        }
    }
}

/** Sanity check that the contract itself passes for the reference. */
class DirectDifferenceTest : DifferenceFunctionContract() {
    override fun create() = DirectDifference
}
