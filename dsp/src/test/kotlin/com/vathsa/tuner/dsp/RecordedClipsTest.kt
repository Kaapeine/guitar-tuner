package com.vathsa.tuner.dsp

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Real recordings from a Nothing Phone (2a) mic (made with a debug REC button, since removed), guitar in Drop D.
 * The string in each clip was identified from its spectrum, not from the detector.
 *
 * - dropd-D2-a/b: low D; fundamental ~24 dB below the 2nd harmonic → octave-up trap.
 * - dropd-D2-soft: low D plucked softly; fundamental 32 dB down and no odd harmonics.
 *   Indistinguishable from D3 frame-by-frame; kept as a hard case for the neural model.
 * - B3: starts with the D strings still ringing quietly, then the B pluck, then a long
 *   decay into noise where YIN alone drifts to B2 / 50 Hz junk.
 * - dropd-D2-ringout: low D left to ring for ~12 s, down to the noise floor.
 * - speaker-E2-then-A2-a/b: synthetic E2 then A2 (110 Hz) reference tones played from a
 *   MacBook speaker. In the accuracy check A2 read as A1 (55 Hz): through the speaker and
 *   room, some frames repeat more cleanly over 2 periods than 1, fooling the octave check.
 * - G3: G string ringing out to −58 dB in a quiet room.
 */
class RecordedClipsTest {
    private data class Shown(val note: String, val held: Boolean, val levelDb: Double)

    private fun run(name: String): List<Shown> {
        val wav = Wav.resource(name)
        val e = TunerEngine(Yin(wav.sampleRate, 4096))
        val out = mutableListOf<Shown>()
        var i = 0
        while (i < wav.samples.size) {
            val n = minOf(1024, wav.samples.size - i) // same chunking as the app
            e.process(wav.samples.copyOfRange(i, i + n)).forEach { u ->
                u.frequencyHz?.let { out += Shown(nearestNote(it).note.toString(), u.held, u.levelDb) }
            }
            i += n
        }
        return out
    }

    private fun assertMostly(name: String, want: String, minFraction: Double) {
        val shown = run(name).filter { !it.held }
        val ok = shown.count { it.note == want }
        val frac = ok.toDouble() / shown.size
        assertTrue(
            shown.isNotEmpty() && frac >= minFraction,
            "$name: $ok/${shown.size} frames shown as $want (%.0f%%); got ${shown.groupingBy { it.note }.eachCount()}".format(frac * 100),
        )
    }

    @Test fun `low D (a) reads D2, not D3`() = assertMostly("dropd-D2-a.wav", "D2", 0.95)
    @Test fun `low D (b) reads D2, not D3`() = assertMostly("dropd-D2-b.wav", "D2", 0.95)
    @Test fun `G string`() = assertMostly("G3.wav", "G3", 0.95)

    @Test
    fun `low D ringing out never slips to D3 and doesn't flicker held`() {
        val shown = run("dropd-D2-ringout.wav")
        val notes = shown.groupingBy { it.note }.eachCount()
        assertTrue(notes.keys == setOf("D2"), "showed $notes")
        // While the string is still loud, frames should be live (not dimmed as held).
        val loudHeld = shown.count { it.held && it.levelDb > -35 }
        assertTrue(loudHeld == 0, "$loudHeld loud frames marked held")
    }

    @Test
    fun `speaker reference tones never read below 60 Hz`() {
        for (name in listOf("speaker-E2-then-A2-a.wav", "speaker-E2-then-A2-b.wav")) {
            val x = Wav.resource(name).samples
            val yin = Yin(48_000, 4096)
            var i = 0
            while (i + 4096 <= x.size) {
                val f = x.copyOfRange(i, i + 4096)
                val r = yin.detect(f)
                assertTrue(r == null || r.frequencyHz >= 60.0, "$name at %.2fs read %.1f Hz".format(i / 48000.0, r?.frequencyHz))
                i += 2048
            }
        }
    }

    @Test fun `A string`() = assertMostly("A2.wav", "A2", 0.95)
    @Test fun `D string`() = assertMostly("D3.wav", "D3", 0.95)
    @Test fun `high E string`() = assertMostly("E4.wav", "E4", 0.95)

    @Test
    fun `B string holds B3 through its decay`() {
        val shown = run("B3.wav")
        val start = shown.indexOfFirst { it.note == "B3" }
        assertTrue(start >= 0, "never showed B3")
        val after = shown.drop(start)
        val wrong = after.filter { it.note != "B3" }
        assertTrue(wrong.isEmpty(), "after the pluck, ${wrong.size}/${after.size} frames left B3: ${wrong.groupingBy { it.note }.eachCount()}")
    }
}

/**
 * Quiet-guitar versions of the real clips (e.g. an unplugged electric): turned down 20 dB,
 * with room noise added back at a quiet room's level (−66 dB). Notes must still be heard.
 */
class QuietGuitarTest {
    private fun quiet(x: FloatArray): FloatArray {
        val g = 0.1f // −20 dB
        val a = Math.pow(10.0, -66.0 / 20) * Math.sqrt(3.0)
        val r = kotlin.random.Random(1)
        return FloatArray(x.size) { (x[it] * g + r.nextDouble(-a, a)).toFloat() }
    }

    private fun shownNotes(x: FloatArray): List<String> {
        val e = TunerEngine(Yin(48_000, 4096))
        return x.toList().chunked(1024).flatMap { e.process(it.toFloatArray()) }
            .filter { !it.held }.mapNotNull { u -> u.frequencyHz?.let { nearestNote(it).note.toString() } }
    }

    private fun check(name: String, want: String) {
        val x = Wav.resource(name).samples
        val loud = shownNotes(x).count { it == want }
        val q = shownNotes(quiet(x))
        val right = q.count { it == want }
        assertTrue(right >= loud * 0.8, "$name: heard $right frames quietly vs $loud at full level")
        assertTrue(right >= q.size * 0.95, "$name: wrong notes when quiet: ${q.groupingBy { it }.eachCount()}")
    }

    @Test fun `quiet A`() = check("A2.wav", "A2")
    @Test fun `quiet D`() = check("D3.wav", "D3")
    @Test fun `quiet high E`() = check("E4.wav", "E4")
    @Test fun `quiet low D`() = check("dropd-D2-b.wav", "D2")
}
