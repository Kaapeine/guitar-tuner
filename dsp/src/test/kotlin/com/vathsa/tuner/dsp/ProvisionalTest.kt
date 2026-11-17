package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class ProvisionalTest {
    private val sr = 48_000

    private fun feed(e: TunerEngine, x: FloatArray) = x.toList().chunked(512).flatMap { e.process(it.toFloatArray()) }

    @Test
    fun `a pluck shows provisionally well before it confirms`() {
        val e2 = Note.parse("E2").frequency()
        val e = TunerEngine(Yin(sr, 4096))
        val ups = feed(e, FloatArray(sr / 2) + Signals.guitarLike(e2, sr, sr)).drop(sr / 2 / 512)
        val firstProvisional = ups.indexOfFirst { it.provisionalHz != null }
        val firstConfirmed = ups.indexOfFirst { it.frequencyHz != null }
        assertTrue(firstProvisional in 0 until firstConfirmed, "provisional at $firstProvisional, confirmed at $firstConfirmed")
        assertTrue((firstConfirmed - firstProvisional) * 512 * 1000 / sr >= 60, "less than 60 ms earlier")
        assertTrue(ups.mapNotNull { it.provisionalHz }.all { abs(cents(it, e2)) < 10 })
    }

    @Test
    fun `a string slipping an octave mid-decay is never shown provisionally`() {
        val e = TunerEngine(Yin(sr, 4096))
        feed(e, Signals.sawtooth(Note.parse("A2").frequency(), sr, sr / 2))
        // Same level, octave up, no attack.
        val ups = feed(e, Signals.sawtooth(Note.parse("A3").frequency(), sr, sr))
        assertTrue(ups.none { it.provisionalHz != null })
    }

    @Test
    fun `switching strings shows the new string provisionally`() {
        val e = TunerEngine(Yin(sr, 4096))
        val d3 = Note.parse("D3").frequency()
        feed(e, Signals.sawtooth(Note.parse("A2").frequency(), sr, sr / 2).map { it * 0.25f }.toFloatArray())
        val ups = feed(e, Signals.sawtooth(d3, sr, sr / 2))
        val first = ups.indexOfFirst { u -> u.provisionalHz?.let { abs(cents(it, d3)) < 50 } == true }
        val confirmed = ups.indexOfFirst { u -> u.frequencyHz?.let { abs(cents(it, d3)) < 50 } == true }
        assertTrue(first in 0 until confirmed, "provisional at $first, confirmed at $confirmed")
    }

    @Test
    fun `turned off means never provisional`() {
        val e = TunerEngine(Yin(sr, 4096), provisionalSpanMillis = null)
        val ups = feed(e, FloatArray(sr / 2) + Signals.guitarLike(Note.parse("E2").frequency(), sr, sr))
        assertTrue(ups.none { it.provisionalHz != null })
    }
}
