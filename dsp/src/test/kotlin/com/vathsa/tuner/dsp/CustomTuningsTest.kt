package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CustomTuningsTest {
    private fun notes(s: String) = s.split(" ").map(Note::parse)
    private val presets = Tunings.all.map { it.name }

    @Test
    fun encodeDecodeRoundTrips() {
        val ts = listOf(
            Tuning("Open D", notes("D2 A2 D3 F#3 A3 D4")),
            Tuning("My bass", notes("C#1 F#1 B1 E2"), flats = true, instrument = Instrument.Bass),
            Tuning("Uke: odd | name", notes("A4 D4 F#4 B4"), instrument = Instrument.Ukulele),
        )
        assertEquals(ts, CustomTunings.decode(CustomTunings.encode(ts)))
    }

    @Test
    fun namesLoseTabsAndNewlines() {
        val t = Tuning("a\tb\nc", notes("E2 A2"))
        assertEquals("a b c", CustomTunings.decode(CustomTunings.encode(listOf(t))).single().name)
    }

    @Test
    fun badLinesAreSkipped() {
        val good = CustomTunings.encode(listOf(Tuning("Ok", notes("E2 A2 D3 G3 B3 E4"))))
        val text = listOf("garbage", "Guitar\tfalse\tE2 X9\tBad note", "Banjo\tfalse\tE2\tBad inst", good, "").joinToString("\n")
        assertEquals(listOf("Ok"), CustomTunings.decode(text).map { it.name })
        assertEquals(emptyList(), CustomTunings.decode(""))
    }

    @Test
    fun validTuningHasNoProblem() {
        assertNull(CustomTunings.problem("Open D", notes("D2 A2 D3 F#3 A3 D4"), Instrument.Guitar, presets))
        assertNull(CustomTunings.problem("7-string", notes("B1 E2 A2 D3 G3 B3 E4"), Instrument.Guitar, presets))
        assertNull(CustomTunings.problem("6-string bass", notes("B0 E1 A1 D2 G2 C3"), Instrument.Bass, presets))
    }

    @Test
    fun problems() {
        val std = notes("E2 A2 D3 G3 B3 E4")
        assertNotNull(CustomTunings.problem("  ", std, Instrument.Guitar, presets))
        assertNotNull(CustomTunings.problem("x".repeat(21), std, Instrument.Guitar, presets))
        assertNotNull(CustomTunings.problem("drop d", std, Instrument.Guitar, presets), "case-insensitive clash")
        assertNotNull(CustomTunings.problem("Empty", emptyList(), Instrument.Guitar, presets))
        assertNotNull(CustomTunings.problem("Nine", std + notes("A4 B4 C5"), Instrument.Guitar, presets))
        val low = CustomTunings.problem("8-string", notes("F#1 B1 E2 A2 D3 G3 B3 E4"), Instrument.Guitar, presets)
        assertEquals("F#1 is too low for guitar", low)
        assertEquals("C7 is too high for ukulele", CustomTunings.problem("High", notes("C7"), Instrument.Ukulele, presets))
    }

    @Test
    fun everyPresetIsAValidCustomTuningShape() {
        // Same rules for presets, so "start from a preset" always gives something saveable.
        for (t in Tunings.all) {
            assertNull(CustomTunings.problem(t.name + " copy", t.strings, t.instrument, presets), t.name)
        }
    }

    @Test
    fun provisionalFilter() {
        val e2 = Note.parse("E2").frequency()
        assertTrue(plausibleProvisional(e2 * 1.03, Tunings.Standard)) // ~51 cents sharp
        assertFalse(plausibleProvisional(1271.0, Tunings.Standard)) // a click
        assertTrue(plausibleProvisional(1271.0, null)) // chromatic shows everything
        // Follows A4: at 432, an E2 played at 440-pitch is ~32 cents sharp, still near.
        assertTrue(plausibleProvisional(e2, Tunings.Standard, a4 = 432.0))
        val c2 = Note.parse("C2")
        assertTrue(plausibleProvisional(e2, Tunings.CStandard, target = c2)) // 4 semitones sharp
        assertFalse(plausibleProvisional(1271.0, Tunings.CStandard, target = c2))
        assertTrue(abs(cents(e2, Note.parse("E2").frequency(432.0))) < 100)
    }
}
