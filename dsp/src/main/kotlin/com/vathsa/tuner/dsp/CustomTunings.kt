package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.pow

/** Rules and storage format for user-made tunings. */
object CustomTunings {
    const val MAX_NAME_LENGTH = 20
    const val MIN_STRINGS = 1
    const val MAX_STRINGS = 8

    /** Lowest A4 setting the app allows; ranges are checked at this pitch and the highest. */
    const val A4_MIN = 415
    const val A4_MAX = 466

    /**
     * Why [name]/[strings] can't be saved, or null if they can. [otherNames] are the names
     * already taken (presets and other custom tunings, excluding the one being edited).
     */
    fun problem(name: String, strings: List<Note>, instrument: Instrument, otherNames: Collection<String>): String? {
        val n = name.trim()
        if (n.isEmpty()) return "Give it a name"
        if (n.length > MAX_NAME_LENGTH) return "Name is too long (max $MAX_NAME_LENGTH characters)"
        if (otherNames.any { it.equals(n, ignoreCase = true) }) return "\"$n\" is already taken"
        if (strings.size !in MIN_STRINGS..MAX_STRINGS) return "Use $MIN_STRINGS to $MAX_STRINGS strings"
        for (s in strings) {
            if (!fits(s, instrument)) {
                return if (s.frequency(A4_MIN.toDouble()) * FLAT_MARGIN < instrument.minHz) {
                    "$s is too low for ${instrument.label.lowercase()}"
                } else {
                    "$s is too high for ${instrument.label.lowercase()}"
                }
            }
        }
        return null
    }

    /** 100 cents flat, at the lowest A4, must still be inside the detector's range. */
    private val FLAT_MARGIN = 2.0.pow(-100 / 1200.0)

    fun fits(note: Note, instrument: Instrument): Boolean =
        note.frequency(A4_MIN.toDouble()) * FLAT_MARGIN >= instrument.minHz &&
            note.frequency(A4_MAX.toDouble()) <= instrument.maxHz

    /**
     * One tuning per line: `instrument<TAB>flats<TAB>notes<TAB>name`, name last so it can
     * hold anything but tabs and newlines (stripped on save).
     */
    fun encode(tunings: List<Tuning>): String = tunings.joinToString("\n") { t ->
        listOf(t.instrument.name, t.flats.toString(), t.strings.joinToString(" "), cleanName(t.name)).joinToString("\t")
    }

    /** Inverse of [encode]. Lines that don't parse are skipped, so bad data never crashes the app. */
    fun decode(text: String): List<Tuning> = text.lineSequence().mapNotNull { line ->
        val parts = line.split("\t", limit = 4)
        if (parts.size != 4) return@mapNotNull null
        runCatching {
            Tuning(
                name = parts[3],
                strings = parts[2].split(" ").map(Note::parse),
                flats = parts[1].toBooleanStrict(),
                instrument = Instrument.valueOf(parts[0]),
            )
        }.getOrNull()?.takeIf { it.name.isNotBlank() && it.strings.isNotEmpty() }
    }.toList()

    fun cleanName(name: String) = name.replace(Regex("[\\t\\r\\n]"), " ").trim()

    /** The instrument's standard tuning: where a new custom tuning starts. */
    fun starter(instrument: Instrument): Tuning = when (instrument) {
        Instrument.Guitar -> Tunings.Standard
        Instrument.Bass -> Tunings.BassStandard
        Instrument.Ukulele -> Tunings.Ukulele
    }
}

/**
 * Whether a provisional (not yet confirmed) reading is worth showing. In a tuning, only
 * near one of its strings: that hides pick noise, other strings' overtones and most of a
 * voice. Chromatic mode has nothing to compare against, so it shows everything. With a [target]
 * string only that one counts, and it may be far off: it's likely coming from another tuning.
 */
fun plausibleProvisional(frequencyHz: Double, tuning: Tuning?, a4: Double = Note.A4_DEFAULT, target: Note? = null): Boolean =
    if (target != null) abs(cents(frequencyHz, target.frequency(a4))) < 700
    else tuning == null || tuning.strings.any { abs(cents(frequencyHz, it.frequency(a4))) < 100 }
