package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YinTest {
    private val sampleRate = 48_000
    private val frameSize = 4096
    private val yin = Yin(sampleRate, frameSize)

    private val openStrings = Tunings.Standard.strings.map { it.frequency() }

    /** Each open string, plus versions 15 cents sharp and flat. */
    private val targets = openStrings.flatMap { f -> listOf(-15.0, 0.0, 15.0).map { c -> f * 2.0.pow(c / 1200) } }

    private fun assertWithinCents(signal: FloatArray, expectedHz: Double, toleranceCents: Double) {
        val result = assertNotNull(yin.detect(signal), "no pitch for %.2f Hz".format(expectedHz))
        val err = cents(result.frequencyHz, expectedHz)
        assertTrue(
            abs(err) < toleranceCents,
            "expected %.3f Hz, got %.3f Hz (%.3f cents off, tolerance %.1f)"
                .format(expectedHz, result.frequencyHz, err, toleranceCents),
        )
    }

    @Test
    fun `sine waves on and around every open string`() {
        for (f in targets) assertWithinCents(Signals.sine(f, sampleRate, frameSize), f, 1.0)
    }

    @Test
    fun `sawtooth waves on and around every open string`() {
        for (f in targets) assertWithinCents(Signals.sawtooth(f, sampleRate, frameSize), f, 1.0)
    }

    @Test
    fun `weak fundamental does not cause octave errors`() {
        for (f in targets) {
            for (seed in 1..5) {
                assertWithinCents(Signals.guitarLike(f, sampleRate, frameSize, seed), f, 1.0)
            }
        }
    }

    /**
     * Low strings through a phone mic: the fundamental is mostly filtered out and the
     * 2nd harmonic dominates, which tempts YIN to report one octave up.
     * Seen on a real device: Drop D low string (D2) read as D3 in ~half the frames.
     */
    @Test
    fun `low strings with almost no fundamental stay in the right octave`() {
        val lowStrings = listOf("C2", "D2", "E2", "F2", "G2", "A2").map { Note.parse(it).frequency() }
        val phoneMicAmps = listOf(0.04, 1.0, 0.35, 0.55, 0.25, 0.3, 0.12, 0.15, 0.06, 0.05)
        for (f in lowStrings) {
            for (seed in 1..8) {
                val sig = Signals.harmonics(
                    f, sampleRate, frameSize, phoneMicAmps,
                    random = kotlin.random.Random(seed), decayPerSecond = 2.0,
                )
                assertWithinCents(Signals.addNoise(sig, snrDb = 30.0, seed = seed), f, 3.0)
            }
        }
    }

    /** Harsher version: odd harmonics weak too, so the wave nearly repeats every half period. */
    @Test
    fun `weak odd harmonics are resolved by the octave check`() {
        val weakOdd = listOf(0.03, 1.0, 0.12, 0.6, 0.08, 0.3, 0.05, 0.15)
        val without = Yin(sampleRate, frameSize, octaveRatio = 0.0)
        for (name in listOf("C2", "D2", "E2", "G2", "A2")) {
            val f = Note.parse(name).frequency()
            for (seed in 1..10) {
                val sig = Signals.addNoise(
                    Signals.harmonics(f, sampleRate, frameSize, weakOdd, kotlin.random.Random(seed), 2.0),
                    snrDb = 30.0, seed = seed,
                )
                assertWithinCents(sig, f, 3.0)
                // Guard against the test going soft: without the check this signal fails.
                val r = assertNotNull(without.detect(sig))
                assertTrue(cents(r.frequencyHz, f) > 1100, "$name seed $seed no longer octave-ambiguous")
            }
        }
    }

    @Test
    fun `octave check never looks past the search range`() {
        // 99 Hz: twice the period is just past the 50 Hz floor. Used to be read as 50 Hz.
        val f = 99.0
        val sig = Signals.addNoise(Signals.guitarLike(f, sampleRate, frameSize), snrDb = 20.0)
        assertWithinCents(sig, f, 3.0)
        val off = Yin(sampleRate, frameSize, octaveRatio = 0.0).detect(sig)
        assertTrue(off != null && abs(cents(off.frequencyHz, f)) < 3, "octaveRatio=0 should disable the check")
    }

    @Test
    fun `true octave-up notes are not pulled down an octave`() {
        // Same tones as above but genuinely an octave higher, with a strong fundamental.
        for (name in listOf("C3", "D3", "E3", "G3", "A3")) {
            val f = Note.parse(name).frequency()
            for (seed in 1..5) {
                assertWithinCents(Signals.guitarLike(f, sampleRate, frameSize, seed), f, 1.0)
                assertWithinCents(Signals.sine(f, sampleRate, frameSize), f, 1.0)
            }
        }
    }

    @Test
    fun `pitch outside the search range is rejected, not clamped to the edge`() {
        // True pitch just below the floor: the dip slopes down into the edge of the
        // search range, so a naive search "finds" the edge itself (seen on device: 49.97 Hz).
        val narrow = Yin(sampleRate, frameSize, minFrequencyHz = 55.0, maxFrequencyHz = 1400.0)
        for (f in listOf(50.0, 52.0, 53.5)) {
            val r = narrow.detect(Signals.sine(f, sampleRate, frameSize))
            assertNull(r, "for $f Hz reported ${r?.frequencyHz} Hz")
        }
        // Same at the top: true pitch just above the ceiling.
        val low = Yin(sampleRate, frameSize, minFrequencyHz = 50.0, maxFrequencyHz = 1000.0)
        for (f in listOf(1030.0, 1060.0)) {
            val r = low.detect(Signals.sine(f, sampleRate, frameSize))
            assertNull(r, "for $f Hz reported ${r?.frequencyHz} Hz")
        }
    }

    @Test
    fun `noisy guitar-like signal at 20 dB SNR`() {
        for (f in targets) {
            val noisy = Signals.addNoise(Signals.guitarLike(f, sampleRate, frameSize), snrDb = 20.0)
            assertWithinCents(noisy, f, 3.0)
        }
    }

    @Test
    fun `chromatic sweep from C2 to E5`() {
        for (midi in Note.parse("C2").midi..Note.parse("E5").midi) {
            val f = Note(midi).frequency()
            assertWithinCents(Signals.sawtooth(f, sampleRate, frameSize), f, 1.0)
        }
    }

    @Test
    fun `works at 44_1 kHz too`() {
        val yin441 = Yin(44_100, frameSize)
        for (f in openStrings) {
            val r = assertNotNull(yin441.detect(Signals.guitarLike(f, 44_100, frameSize)))
            assertTrue(abs(cents(r.frequencyHz, f)) < 1.0, "got ${r.frequencyHz} for $f")
        }
    }

    @Test
    fun `silence gives no pitch`() {
        assertNull(yin.detect(FloatArray(frameSize)))
    }

    @Test
    fun `white noise gives no pitch`() {
        for (seed in 1..10) assertNull(yin.detect(Signals.whiteNoise(frameSize, seed)), "seed $seed")
    }

    @Test
    fun `clean tones have high confidence`() {
        for (f in openStrings) {
            val r = assertNotNull(yin.detect(Signals.sine(f, sampleRate, frameSize)))
            assertTrue(r.confidence > 0.95, "confidence ${r.confidence} for $f")
        }
    }
}
