package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrameSlicerTest {
    @Test
    fun `emits overlapping frames regardless of chunk size`() {
        val input = FloatArray(10_000) { it.toFloat() }
        for (chunk in listOf(1, 7, 512, 960, 4096, 10_000)) {
            val slicer = FrameSlicer(frameSize = 1000, hop = 500)
            val starts = mutableListOf<Float>()
            var i = 0
            while (i < input.size) {
                val n = minOf(chunk, input.size - i)
                slicer.push(input.copyOfRange(i, i + n)) { frame ->
                    // Frame must be contiguous input.
                    for (k in 1 until frame.size) assertEquals(frame[k - 1] + 1, frame[k])
                    starts += frame[0]
                }
                i += n
            }
            assertEquals((0..18).map { it * 500f }, starts, "chunk=$chunk")
        }
    }
}

class NoiseGateTest {
    @Test
    fun `hysteresis between open and close thresholds`() {
        val gate = NoiseGate(openDb = -50.0, closeDb = -55.0)
        assertFalse(gate.update(-52.0)) // below open
        assertTrue(gate.update(-49.0)) // opens
        assertTrue(gate.update(-54.0)) // stays open above close
        assertFalse(gate.update(-56.0)) // closes
        assertFalse(gate.update(-52.0)) // needs to reach open again
    }

    @Test
    fun `rms level of known signals`() {
        assertEquals(0.0, rmsDb(FloatArray(100) { 1f }), 1e-9)
        assertEquals(-6.0206, rmsDb(FloatArray(100) { 0.5f }), 1e-3)
        assertTrue(rmsDb(FloatArray(100)) < -150)
    }
}

class AdaptiveNoiseGateTest {
    private val fps = 48_000.0 / 2048 // ~23 frames/s, as in the app

    private fun gate() = AdaptiveNoiseGate(framesPerSecond = fps)
    private fun seconds(s: Double) = (s * fps).toInt()

    /** Room noise like the first device test: wanders between −51 and −56 dB. */
    private fun room(i: Int) = -53.5 + 2.5 * kotlin.math.sin(i * 0.7)

    @Test
    fun `learns the room noise from the device test and then stays shut`() {
        // The gate may open briefly while it learns the room (pitch checks in the engine
        // keep that from showing anything), but must settle within ~2 s.
        val g = gate()
        repeat(seconds(2.0)) { g.update(room(it)) }
        repeat(seconds(10.0)) { assertFalse(g.update(room(it)), "opened at frame $it after settling") }
    }

    @Test
    fun `opens for a note in that room and closes when it stops`() {
        val g = gate()
        repeat(seconds(3.0)) { g.update(room(it)) }
        assertTrue(g.update(-25.0))
        repeat(seconds(5.0)) { assertTrue(g.update(-25.0 - it * 0.05), "note frame $it") } // decaying note
        assertFalse(g.update(room(0)))
    }

    @Test
    fun `a long note barely moves the floor`() {
        val g = gate()
        repeat(seconds(3.0)) { g.update(room(it)) }
        val before = g.floorDb
        repeat(seconds(5.0)) { g.update(-20.0) }
        assertTrue(g.floorDb - before < 12, "floor rose ${g.floorDb - before} dB")
        g.update(room(1))
        assertTrue(abs(g.floorDb - room(1)) < 0.01, "floor didn't snap back to the room")
    }

    @Test
    fun `very quiet room is clamped at -75 dB`() {
        val g = gate()
        repeat(seconds(2.0)) { g.update(-95.0) }
        assertEquals(-75.0, g.openDb, 1e-9)
        assertFalse(g.update(-80.0))
        assertTrue(g.update(-70.0))
    }

    @Test
    fun `a quiet guitar 20 dB above the room opens the gate`() {
        val g = gate()
        repeat(seconds(3.0)) { g.update(-66.0 + kotlin.math.sin(it * 0.7)) }
        assertTrue(g.update(-46.0), "openDb=${g.openDb}")
    }

    @Test
    fun `loud room settles at the clamp`() {
        val g = gate()
        repeat(seconds(20.0)) { g.update(-36.0) }
        assertEquals(-30.0, g.openDb, 1e-9)
        assertFalse(g.update(-36.0))
        assertTrue(g.update(-20.0))
    }
}

class PitchSmootherTest {
    @Test
    fun `single octave spike is rejected by the median`() {
        val s = PitchSmoother()
        repeat(5) { s.push(110.0) }
        val out = s.push(220.0)
        assertTrue(abs(cents(out, 110.0)) < 0.01, "got $out")
    }

    @Test
    fun `converges to a slightly detuned steady pitch`() {
        val s = PitchSmoother()
        repeat(5) { s.push(110.0) }
        var out = 0.0
        repeat(20) { out = s.push(111.0) }
        assertTrue(abs(cents(out, 111.0)) < 0.1, "got $out")
    }

    @Test
    fun `big jump snaps instead of sliding`() {
        val s = PitchSmoother()
        repeat(5) { s.push(110.0) }
        val outs = (1..3).map { s.push(146.83) }
        // Median flips on the 3rd new value; output should be exactly the new pitch then.
        assertEquals(146.83, outs.last(), 1e-9)
    }
}

class TunerEngineTest_NoPluck {
    private val sr = 48_000

    @Test
    fun `a different note without a new pluck is ignored at first, then accepted if it persists`() {
        val e = TunerEngine(Yin(sr, 4096))
        val a2 = Note.parse("A2").frequency()
        val a3 = Note.parse("A3").frequency()
        e.process(Signals.sawtooth(a2, sr, sr / 2))
        // Same level, octave up, no attack: like a fading string slipping an octave.
        val ups = e.process(Signals.sawtooth(a3, sr, sr * 2))
        val firstA3 = ups.indexOfFirst { u -> u.frequencyHz?.let { abs(cents(it, a3)) < 5 } == true }
        // Held on A2 for ~1.5 s, then the persistent A3 wins.
        val ms = firstA3 * e.hop * 1000 / sr
        assertTrue(ms in 1280..1710, "switched after $ms ms")
        assertTrue(ups.take(firstA3).all { u -> u.frequencyHz?.let { abs(cents(it, a2)) < 5 } == true })
    }
}

class TunerEngineClickTest {
    private val sr = 48_000

    /** ~8 ms loud ping, like tapping the phone. */
    private fun click() = Signals.sine(1271.0, sr, 400).map { it * 3f }.toFloatArray()

    @Test
    fun `a click in silence shows nothing`() {
        val e = TunerEngine(Yin(sr, 4096))
        val sig = FloatArray(sr / 2) + click() + FloatArray(sr)
        val shown = e.process(sig).mapNotNull { it.frequencyHz }
        assertTrue(shown.isEmpty(), "showed $shown")
    }

    @Test
    fun `a click while a note rings does not replace it`() {
        val e = TunerEngine(Yin(sr, 4096))
        val a2 = Note.parse("A2").frequency()
        val note = Signals.sawtooth(a2, sr, sr * 2)
        val c = click()
        for (k in c.indices) note[sr + k] += c[k]
        val shown = e.process(note).mapNotNull { it.frequencyHz }
        val off = shown.filter { abs(cents(it, a2)) > 50 }
        assertTrue(off.isEmpty(), "left A2: $off")
    }

    /** Harmonic tone whose pitch glides like a voice (~400 cents/s), not steady like a string. */
    private fun glide(fromHz: Double, centsPerSecond: Double, seconds: Double): FloatArray {
        val n = (sr * seconds).toInt()
        var phase = 0.0
        return FloatArray(n) { i ->
            val f = fromHz * Math.pow(2.0, centsPerSecond * i / sr / 1200)
            phase += 2 * Math.PI * f / sr
            (0.3 * (sin(phase) + 0.5 * sin(2 * phase) + 0.3 * sin(3 * phase))).toFloat()
        }
    }

    @Test
    fun `a voice-like gliding tone does not show a note`() {
        for (rate in listOf(400.0, -400.0, 600.0)) {
            val e = TunerEngine(Yin(sr, 4096))
            val sig = FloatArray(sr / 2) + glide(180.0, rate, 0.6) + FloatArray(sr / 2)
            val shown = e.process(sig).mapNotNull { it.frequencyHz }
            assertTrue(shown.isEmpty(), "rate $rate c/s showed ${shown.size} frames")
        }
    }

    @Test
    fun `suppressed misreads are not marked held`() {
        // Held dims the display; a still-ringing note shouldn't flicker dim/bright.
        val e = TunerEngine(Yin(sr, 4096))
        val a2 = Note.parse("A2").frequency()
        e.process(Signals.sawtooth(a2, sr, sr / 2))
        val ups = e.process(Signals.sawtooth(Note.parse("A3").frequency(), sr, sr / 2))
        assertTrue(ups.none { it.held }, "held frames while sound was present")
    }
}

class TunerEngineTest {
    private val sr = 48_000
    private val frame = 4096

    private fun engine() = TunerEngine(Yin(sr, frame))

    private fun feed(e: TunerEngine, signal: FloatArray, chunk: Int = 960): List<TunerEngine.Update> {
        val out = mutableListOf<TunerEngine.Update>()
        var i = 0
        while (i < signal.size) {
            val n = minOf(chunk, signal.size - i)
            out += e.process(signal.copyOfRange(i, i + n))
            i += n
        }
        return out
    }

    @Test
    fun `plucked low E settles within a cent`() {
        val f = Note.parse("E2").frequency()
        val updates = feed(engine(), Signals.guitarLike(f, sr, sr))
        val last = updates.last()
        val hz = assertNotNull(last.frequencyHz)
        assertFalse(last.held)
        assertTrue(abs(cents(hz, f)) < 1.0, "got $hz")
    }

    @Test
    fun `holds the last pitch briefly after silence, then clears`() {
        val e = engine()
        val f = Note.parse("A2").frequency()
        feed(e, Signals.sawtooth(f, sr, sr / 2))
        val after = feed(e, FloatArray(sr * 2))
        // Frames overlap, so the first frame or two after the cut still contain the note.
        val firstHeld = after.indexOfFirst { it.held }
        // Held starts once frames stop containing the note, plus 150 ms of misses.
        val heldAfterMs = firstHeld * e.hop * 1000 / sr
        assertTrue(heldAfterMs in 120..260, "first held frame after $heldAfterMs ms")
        assertNotNull(after[firstHeld].frequencyHz)
        // 800 ms hold.
        assertNull(after.last().frequencyHz)
        val heldMs = after.count { it.held } * e.hop * 1000 / sr
        assertTrue(heldMs in 550..900, "held for $heldMs ms")
    }

    @Test
    fun `switches strings quickly`() {
        val e = engine()
        val a2 = Note.parse("A2").frequency()
        val d3 = Note.parse("D3").frequency()
        // A2 has faded 12 dB by the time D3 is plucked: the level jump is the new pluck.
        feed(e, Signals.sawtooth(a2, sr, sr / 2).map { it * 0.25f }.toFloatArray())
        val updates = feed(e, Signals.sawtooth(d3, sr, sr / 2))
        val firstOnD3 = updates.indexOfFirst { u ->
            u.frequencyHz?.let { abs(cents(it, d3)) < 2 } == true
        }
        // Frames straddling the change + the confirm span. Was ≤ 5 hops at 2048 (213 ms).
        val ms = (firstOnD3 + 1) * e.hop * 1000 / sr
        assertTrue(ms <= 213, "took $ms ms")
    }

    @Test
    fun `quiet signal stays below the gate`() {
        val f = Note.parse("A2").frequency()
        val quiet = Signals.sawtooth(f, sr, sr).map { it * 0.001f }.toFloatArray()
        val updates = feed(engine(), quiet)
        assertTrue(updates.all { it.frequencyHz == null })
        assertTrue(updates.all { it.levelDb < -55 })
    }

    @Test
    fun `output does not depend on chunk size`() {
        val sig = Signals.guitarLike(Note.parse("G3").frequency(), sr, sr)
        val a = feed(engine(), sig, chunk = 128)
        val b = feed(engine(), sig, chunk = 4800)
        assertEquals(a, b)
    }
}
