package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MetronomeTest {
    private fun run(m: MetronomeRenderer, frames: Int, chunk: Int = 256): Pair<FloatArray, List<MetronomeRenderer.Beat>> {
        val out = FloatArray(frames)
        val beats = mutableListOf<MetronomeRenderer.Beat>()
        val buf = FloatArray(chunk)
        var i = 0
        while (i < frames) {
            val n = minOf(chunk, frames - i)
            m.render(buf, n) { beats += it }
            buf.copyInto(out, i, 0, n)
            i += n
        }
        return out to beats
    }

    @Test
    fun `beats land on exact samples`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 120.0 }
        val (_, beats) = run(m, 48_000 * 5)
        assertEquals((0 until 10).map { it * 24_000L }, beats.map { it.frame })
    }

    @Test
    fun `fractional intervals don't drift`() {
        // 47 BPM at 44.1 kHz = 56297.87… frames per beat.
        val m = MetronomeRenderer(44_100).apply { bpm = 47.0 }
        val beats = run(m, 44_100 * 60 * 20, chunk = 4096).second // 20 minutes
        val interval = 60.0 * 44_100 / 47
        for (b in beats) assertEquals(ceil(b.serial * interval).toLong(), b.frame, "beat ${b.serial}")
        assertTrue(beats.size > 900)
    }

    @Test
    fun `output does not depend on buffer size`() {
        fun make() = MetronomeRenderer(48_000).apply { bpm = 137.0; beatsPerBar = 3 }
        val a = run(make(), 48_000 * 4, chunk = 7)
        val b = run(make(), 48_000 * 4, chunk = 4096)
        assertContentEquals(a.first, b.first)
        assertEquals(a.second, b.second)
    }

    @Test
    fun `first beat of each bar is accented`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 120.0; beatsPerBar = 3 }
        val (out, beats) = run(m, 48_000 * 4)
        assertEquals(listOf(0, 1, 2, 0, 1, 2, 0, 1), beats.map { it.beatInBar })
        fun peak(b: MetronomeRenderer.Beat) = (0 until 1000).maxOf { abs(out[(b.frame + it).toInt()]) }
        assertTrue(peak(beats[0]) > peak(beats[1]) * 1.3, "accent not louder")
        assertTrue(abs(peak(beats[1]) - peak(beats[2])) < 1e-6)
    }

    @Test
    fun `silent between clicks`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 60.0 }
        val (out, _) = run(m, 48_000)
        val clickLen = 48_000 * 35 / 1000
        assertTrue((clickLen until 48_000).all { out[it] == 0f })
        assertTrue((0 until clickLen).any { out[it] != 0f })
    }

    @Test
    fun `slowing down applies from the last beat`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 120.0 }
        run(m, 1000) // beat 0 at frame 0
        m.bpm = 60.0
        val beats = run(m, 100_000).second
        assertEquals(48_000L, beats.first().frame)
    }

    @Test
    fun `speeding up past the next beat plays it now, not a burst`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 60.0 }
        run(m, 30_000) // beat 0 at 0; next would be at 48000
        m.bpm = 240.0 // interval 12000: the next beat (12000) is already past
        val beats = run(m, 30_000, chunk = 256).second
        assertEquals(listOf(30_000L, 42_000L, 54_000L), beats.map { it.frame })
    }

    @Test
    fun `reset starts again with an accent at frame 0`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 100.0 }
        run(m, 50_000)
        m.reset()
        val first = run(m, 10).second.single()
        assertEquals(MetronomeRenderer.Beat(0, 0, 0, 100.0, Accent.Loud), first)
    }

    @Test
    fun `tempo and bar are clamped`() {
        val m = MetronomeRenderer(48_000)
        m.bpm = 5.0
        assertEquals(MetronomeRenderer.MIN_BPM, m.bpm)
        m.bpm = 1000.0
        assertEquals(MetronomeRenderer.MAX_BPM, m.bpm)
        m.beatsPerBar = 0
        assertEquals(1, m.beatsPerBar)
    }

    private fun peak(out: FloatArray, b: MetronomeRenderer.Beat) =
        (0 until 1000).maxOf { abs(out[(b.frame + it).toInt()]) }

    @Test
    fun `per-beat accents - loud, normal, mute`() {
        val m = MetronomeRenderer(48_000).apply {
            bpm = 120.0
            pattern = listOf(Accent.Normal, Accent.Mute, Accent.Loud)
        }
        val (out, beats) = run(m, 48_000 * 2)
        assertEquals(listOf(Accent.Normal, Accent.Mute, Accent.Loud, Accent.Normal), beats.map { it.accent })
        assertEquals(0f, peak(out, beats[1]), "muted beat must be silent")
        assertTrue(peak(out, beats[2]) > peak(out, beats[0]) * 1.3)
    }

    @Test
    fun `changing bar length keeps existing accents`() {
        val m = MetronomeRenderer(48_000)
        m.pattern = listOf(Accent.Loud, Accent.Mute, Accent.Normal, Accent.Mute)
        m.beatsPerBar = 6
        assertEquals(listOf(Accent.Loud, Accent.Mute, Accent.Normal, Accent.Mute, Accent.Normal, Accent.Normal), m.pattern)
        m.beatsPerBar = 2
        assertEquals(listOf(Accent.Loud, Accent.Mute), m.pattern)
        assertEquals(m.pattern, MetronomeRenderer.decode(MetronomeRenderer.encode(m.pattern)))
        assertNull(MetronomeRenderer.decode("LX"))
    }

    @Test
    fun `speed trainer steps on bar lines and stops at the target`() {
        // 2 beats/bar at 120 BPM, +30 every 2 bars, up to 180.
        val m = MetronomeRenderer(48_000).apply {
            bpm = 120.0
            beatsPerBar = 2
            trainer = SpeedTrainer(stepBpm = 30, everyBars = 2, targetBpm = 180)
        }
        val beats = run(m, 48_000 * 8).second
        val bpms = beats.map { it.bpm }
        // Bars 0–1 at 120, 2–3 at 150, then 180 for good.
        assertEquals(List(4) { 120.0 } + List(4) { 150.0 } + List(bpms.size - 8) { 180.0 }, bpms)
        // Each gap uses the tempo of the beat it starts from; no rounding drift at the switches.
        val f = beats.map { it.frame }
        assertEquals(24_000L, f[4] - f[3]) // last 120 interval
        assertEquals(19_200L, f[5] - f[4]) // first 150 interval
        assertEquals(16_000L, f[9] - f[8]) // 180
    }

    @Test
    fun `speed trainer can slow down`() {
        val m = MetronomeRenderer(48_000).apply {
            bpm = 100.0
            beatsPerBar = 1
            trainer = SpeedTrainer(stepBpm = 15, everyBars = 1, targetBpm = 80)
        }
        val bpms = run(m, 48_000 * 4).second.map { it.bpm }
        assertEquals(listOf(100.0, 85.0, 80.0, 80.0), bpms.take(4))
    }

    @Test
    fun `changing tempo by hand restarts the trainer from it`() {
        val m = MetronomeRenderer(48_000).apply {
            bpm = 120.0
            beatsPerBar = 1
            trainer = SpeedTrainer(stepBpm = 10, everyBars = 1, targetBpm = 200)
        }
        run(m, 48_000) // 120, 130 played
        m.bpm = 60.0
        val bpms = run(m, 48_000 * 3).second.map { it.bpm }
        assertEquals(60.0, bpms.first())
    }

    @Test
    fun `gap bars are silent but still counted`() {
        val m = MetronomeRenderer(48_000).apply {
            bpm = 240.0 // 12000 frames per beat
            beatsPerBar = 2
            gapBars = GapBars(playBars = 1, muteBars = 2)
        }
        val (out, beats) = run(m, 12_000 * 12)
        assertEquals(12, beats.size)
        // Bars: play, gap, gap, play, gap, gap.
        assertEquals(listOf(false, false, true, true, true, true, false, false, true, true, true, true), beats.map { it.gap })
        for (b in beats) assertEquals(!b.gap, peak(out, b) > 0f, "beat ${b.serial}")
    }

    @Test
    fun `first beat can be delayed`() {
        val m = MetronomeRenderer(48_000).apply { bpm = 120.0 }
        m.reset(firstBeatDelayFrames = 10_000.5)
        val beats = run(m, 48_000).second
        assertEquals(listOf(10_001L, 34_001L), beats.map { it.frame })
    }

    @Test
    fun `every sound is a short click within full scale, boost included`() {
        for (sound in ClickSound.entries) for (boost in listOf(false, true)) {
            val m = MetronomeRenderer(48_000).apply { bpm = 60.0; this.sound = sound; this.boost = boost; beatsPerBar = 2 }
            val (out, beats) = run(m, 48_000 * 2)
            val loud = peak(out, beats[0])
            val normal = peak(out, beats[1])
            assertTrue(loud in 0.5f..1f && normal > 0.2f && normal < loud, "$sound boost=$boost: $loud $normal")
            assertTrue((48_000 / 5 until 48_000).all { out[it] == 0f }, "$sound rings too long")
        }
    }

    @Test
    fun `boost makes normal clicks louder`() {
        fun normalPeak(boost: Boolean): Float {
            val m = MetronomeRenderer(48_000).apply { bpm = 60.0; beatsPerBar = 2; this.boost = boost }
            val (out, beats) = run(m, 48_000 * 2)
            return peak(out, beats[1])
        }
        assertTrue(normalPeak(true) > normalPeak(false) * 1.4)
    }

    @Test
    fun `italian tempo names`() {
        assertEquals("Largo", tempoName(50.0))
        assertEquals("Andante", tempoName(90.0))
        assertEquals("Allegro", tempoName(120.0))
        assertEquals("Prestissimo", tempoName(220.0))
    }

    @Test
    fun `tap tempo`() {
        val t = TapTempo()
        assertNull(t.tap(0))
        assertEquals(120.0, t.tap(500)!!, 1e-9)
        assertEquals(120.0, t.tap(1000)!!, 1e-9)
        // Averages the last 4 intervals: 500, 500, 600, 600 → 550 ms.
        t.tap(1600)
        assertEquals(60_000.0 / 550, t.tap(2200)!!, 1e-9)
        // A pause longer than 2 s starts over.
        assertNull(t.tap(5000))
    }
}
