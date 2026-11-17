package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InstrumentTest {
    private val sampleRate = 48_000
    private val frameSize = 4096

    /**
     * Magnitude of a 2nd-order Butterworth high-pass at [cutoffHz]: how a phone mic and its
     * processing roll off the low end. At 100 Hz cutoff, E1 (41 Hz) drops ~15 dB and
     * B0 (31 Hz) ~20 dB, while their 3rd harmonics pass almost untouched.
     */
    private fun highPass(f: Double, cutoffHz: Double): Double {
        val r = (f / cutoffHz).pow(2)
        return r / sqrt(1 + r * r)
    }

    /** A plucked bass as a phone hears it: string spectrum × mic roll-off. */
    private fun bassOnPhone(f: Double, seed: Int, cutoffHz: Double = 100.0): FloatArray {
        val string = listOf(1.0, 0.8, 0.6, 0.45, 0.3, 0.2, 0.12, 0.08, 0.05, 0.03)
        val amps = string.mapIndexed { k, a -> a * highPass(f * (k + 1), cutoffHz) }
        // Normalise so the loudest harmonic is 1, like a mic's auto-gain would.
        val peak = amps.max()
        return Signals.harmonics(f, sampleRate, frameSize, amps.map { it / peak }, Random(seed), decayPerSecond = 2.0)
    }

    private fun detuned(f: Double) = listOf(-30.0, -15.0, 0.0, 15.0, 30.0).map { f * 2.0.pow(it / 1200) }

    private fun assertDetects(yin: Yin, x: FloatArray, expectedHz: Double, toleranceCents: Double, label: String) {
        val r = assertNotNull(yin.detect(x), "$label: no pitch for %.2f Hz".format(expectedHz))
        val err = cents(r.frequencyHz, expectedHz)
        assertTrue(
            abs(err) < toleranceCents,
            "$label: expected %.2f Hz, got %.2f Hz (%.1f cents off)".format(expectedHz, r.frequencyHz, err),
        )
    }

    @Test
    fun guitarDetectorIsUnchanged() {
        // Instrument.Guitar must be exactly what the app shipped with.
        val a = Instrument.Guitar.detector(sampleRate, frameSize)
        val b = Yin(sampleRate, frameSize)
        for (f in Tunings.Standard.strings.map { it.frequency() }) {
            val x = Signals.guitarLike(f, sampleRate, frameSize)
            assertEquals(b.detect(x), a.detect(x))
        }
    }

    @Test
    fun bassStringsOnAPhoneMic() {
        val yin = Instrument.Bass.detector(sampleRate, frameSize)
        val strings = (Tunings.Bass5String.strings + Tunings.BassDropD.strings + Tunings.BassEb.strings).distinct()
        for (note in strings) for (f in detuned(note.frequency())) for (seed in 1..3) {
            assertDetects(yin, bassOnPhone(f, seed), f, 1.0, "$note seed $seed")
        }
    }

    @Test
    fun bassWithAlmostNoFundamental() {
        // Cheaper phones roll off higher. At 150 Hz, B0's fundamental is ~27 dB down.
        val yin = Instrument.Bass.detector(sampleRate, frameSize)
        for (note in Tunings.Bass5String.strings) for (seed in 1..3) {
            assertDetects(yin, bassOnPhone(note.frequency(), seed, cutoffHz = 150.0), note.frequency(), 1.0, "$note seed $seed")
        }
    }

    @Test
    fun bassWorksAt44k() {
        val yin = Instrument.Bass.detector(44_100, frameSize)
        for (note in Tunings.Bass5String.strings) {
            val f = note.frequency()
            val x = Signals.harmonics(f, 44_100, frameSize, listOf(0.3, 1.0, 0.8, 0.5, 0.3), Random(1))
            assertDetects(yin, x, f, 1.0, "$note")
        }
    }

    @Test
    fun ukuleleStrings() {
        val yin = Instrument.Ukulele.detector(sampleRate, frameSize)
        val strings = (Tunings.Ukulele.strings + Tunings.UkuleleLowG.strings + Tunings.BaritoneUke.strings).distinct()
        for (note in strings) for (f in detuned(note.frequency())) for (seed in 1..3) {
            assertDetects(yin, Signals.guitarLike(f, sampleRate, frameSize, seed), f, 1.0, "$note seed $seed")
        }
    }

    @Test
    fun everyPresetFitsItsInstrumentRange() {
        // Even 100 cents flat, each string must be inside the search range with margin.
        for (t in Tunings.all) for (n in t.strings) {
            val lowest = n.frequency() * 2.0.pow(-100 / 1200.0)
            assertTrue(lowest > t.instrument.minHz, "${t.name} ${n}: %.1f Hz below ${t.instrument.minHz}".format(lowest))
        }
    }

    @Test
    fun presetNamesAreUnique() {
        assertEquals(Tunings.all.size, Tunings.all.map { it.name }.toSet().size)
    }
}
