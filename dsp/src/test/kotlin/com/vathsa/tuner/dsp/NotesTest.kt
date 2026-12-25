package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NotesTest {
    @Test
    fun `parse and print notes`() {
        assertEquals(69, Note.parse("A4").midi)
        assertEquals(40, Note.parse("E2").midi)
        assertEquals(61, Note.parse("C#4").midi)
        assertEquals("E2", Note(40).toString())
        assertEquals("C-1", Note(0).toString())
    }

    @Test
    fun `reference frequencies`() {
        assertEquals(440.0, Note.parse("A4").frequency(), 1e-9)
        assertEquals(82.4069, Note.parse("E2").frequency(), 1e-3)
        assertEquals(329.6276, Note.parse("E4").frequency(), 1e-3)
        assertEquals(432.0, Note.parse("A4").frequency(a4 = 432.0), 1e-9)
    }

    @Test
    fun `cents sign and size`() {
        assertEquals(1200.0, cents(880.0, 440.0), 1e-9)
        assertEquals(100.0, cents(Note(70).frequency(), Note(69).frequency()), 1e-9)
        assertTrue(cents(441.0, 440.0) > 0)
        assertTrue(cents(439.0, 440.0) < 0)
    }

    @Test
    fun `nearest note in chromatic mode`() {
        val r = nearestNote(445.0)
        assertEquals("A4", r.note.toString())
        assertEquals(19.56, r.cents, 0.01)
        assertEquals("A#4", nearestNote(455.0).note.toString())
    }

    @Test
    fun `nearest string snaps to the tuning even when far off`() {
        // 77 Hz is ~D#2: closest standard string is still low E.
        val r = Tunings.Standard.nearestString(77.0)
        assertEquals("E2", r.note.toString())
        assertTrue(r.cents < -100)

        assertEquals("D2", Tunings.Dadgad.nearestString(74.0).note.toString())
        assertEquals("C2", Tunings.CStandard.nearestString(66.0).note.toString())
    }

    /** From Standard to C Standard every string starts nearer its neighbour's note, so one has to be chosen. */
    @Test
    fun aChosenStringIsReadHoweverFarOff() {
        val lowE = Note.parse("E2").frequency()
        assertEquals("F2", Tunings.CStandard.nearestString(lowE).note.toString())
        val r = Tunings.CStandard.strings[0].read(lowE)
        assertEquals("C2", r.note.toString())
        assertEquals(400.0, r.cents, 1e-6)
    }

    @Test
    fun `flat tunings are spelled with flats`() {
        assertEquals("Eb Ab Db Gb Bb Eb", Tunings.EbStandard.strings.joinToString(" ") { it.name(Tunings.EbStandard.flats) })
        assertEquals("C F Bb Eb G C", Tunings.CStandard.strings.joinToString(" ") { it.name(Tunings.CStandard.flats) })
        assertEquals("D A D G B E", Tunings.DropD.strings.joinToString(" ") { it.name(Tunings.DropD.flats) })
        assertEquals(Tunings.DropD, Tunings.byName("Drop D"))
    }

    @Test
    fun `guitar tunings have six strings, low to high`() {
        for (t in Tunings.all.filter { it.instrument == Instrument.Guitar }) {
            assertEquals(6, t.strings.size, t.name)
            assertTrue(t.strings.zipWithNext().all { (a, b) -> a.midi < b.midi }, t.name)
            assertTrue(abs(t.strings.first().frequency() - 70) < 20, t.name)
        }
    }

    @Test
    fun `bass tunings have four or five strings, low to high`() {
        for (t in Tunings.all.filter { it.instrument == Instrument.Bass }) {
            assertTrue(t.strings.size in 4..5, t.name)
            assertTrue(t.strings.zipWithNext().all { (a, b) -> a.midi < b.midi }, t.name)
        }
    }

    @Test
    fun `ukulele tunings have four strings`() {
        // Not low to high: standard ukulele is re-entrant (G4 sits above C4).
        for (t in Tunings.all.filter { it.instrument == Instrument.Ukulele }) assertEquals(4, t.strings.size, t.name)
    }
}
