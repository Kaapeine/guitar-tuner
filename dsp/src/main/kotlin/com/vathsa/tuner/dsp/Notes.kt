package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

/** A note in 12-TET, identified by its MIDI number (A4 = 69, E2 = 40). */
data class Note(val midi: Int) {
    val name: String get() = NOTE_NAMES[midi.mod(12)]
    val octave: Int get() = midi.floorDiv(12) - 1

    fun frequency(a4: Double = A4_DEFAULT): Double = a4 * 2.0.pow((midi - 69) / 12.0)

    override fun toString() = "$name$octave"

    companion object {
        const val A4_DEFAULT = 440.0

        fun parse(text: String): Note {
            val match = Regex("""([A-G]#?)(-?\d+)""").matchEntire(text)
                ?: throw IllegalArgumentException("Bad note: $text")
            val index = NOTE_NAMES.indexOf(match.groupValues[1])
            return Note((match.groupValues[2].toInt() + 1) * 12 + index)
        }
    }
}

/** How far [frequencyHz] is from [note], in cents (+ = sharp, − = flat). */
data class NoteReading(val note: Note, val frequencyHz: Double, val targetHz: Double, val cents: Double)

fun cents(frequencyHz: Double, targetHz: Double): Double = 1200.0 * log2(frequencyHz / targetHz)

/** Chromatic mode: the closest note on the whole 12-TET scale. */
fun nearestNote(frequencyHz: Double, a4: Double = Note.A4_DEFAULT): NoteReading {
    val midi = (69 + 12 * log2(frequencyHz / a4)).roundToInt()
    val note = Note(midi)
    val target = note.frequency(a4)
    return NoteReading(note, frequencyHz, target, cents(frequencyHz, target))
}

data class Tuning(val name: String, val strings: List<Note>) {
    /** Instrument mode: the closest string in this tuning, even if it's far off. */
    fun nearestString(frequencyHz: Double, a4: Double = Note.A4_DEFAULT): NoteReading =
        strings
            .map { NoteReading(it, frequencyHz, it.frequency(a4), cents(frequencyHz, it.frequency(a4))) }
            .minBy { abs(it.cents) }
}

object Tunings {
    private fun tuning(name: String, notes: String) =
        Tuning(name, notes.split(" ").map(Note::parse))

    val Standard = tuning("Standard", "E2 A2 D3 G3 B3 E4")
    val EbStandard = tuning("Eb Standard", "D#2 G#2 C#3 F#3 A#3 D#4")
    val CStandard = tuning("C Standard", "C2 F2 A#2 D#3 G3 C4")
    val DropC = tuning("Drop C", "C2 G2 C3 F3 A3 D4")
    val Dadgad = tuning("DADGAD", "D2 A2 D3 G3 A3 D4")
    val OpenG = tuning("Open G", "D2 G2 D3 G3 B3 D4")

    val all = listOf(Standard, EbStandard, CStandard, DropC, Dadgad, OpenG)
}
