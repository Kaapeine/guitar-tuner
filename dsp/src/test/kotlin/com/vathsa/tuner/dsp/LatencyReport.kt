package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.test.Test

/**
 * Prints how long the engine takes to show a note, per hop size. Not a pass/fail test.
 * Run: ./gradlew :dsp:test --tests '*LatencyReport*' --rerun
 *
 * Times are measured from the first sample of the new note to the moment the update is
 * emitted (input fed in 128-sample chunks, so ±2.7 ms resolution).
 */
class LatencyReport {
    private val sr = 48_000

    /** Feeds [before] then [after]; returns ms from the start of [after] to the first update matching [ok]. */
    private fun latency(engine: TunerEngine, before: FloatArray, after: FloatArray, ok: (Double) -> Boolean): Double? {
        val chunk = 128
        var i = 0
        while (i < before.size) {
            val n = minOf(chunk, before.size - i)
            engine.process(before.copyOfRange(i, i + n))
            i += n
        }
        i = 0
        while (i < after.size) {
            val n = minOf(chunk, after.size - i)
            val ups = engine.process(after.copyOfRange(i, i + n))
            i += n
            if (ups.any { u -> u.frequencyHz?.let(ok) == true }) return i * 1000.0 / sr
        }
        return null
    }

    private fun fmt(ms: Double?) = ms?.let { "%4.0f ms".format(it) } ?: "  never"

    @Test
    fun report() {
        val e2 = Note.parse("E2").frequency()
        val a2 = Note.parse("A2").frequency()
        val d3 = Note.parse("D3").frequency()
        val silence = FloatArray(sr / 2)
        println("hop    | E2 from silence: note (±50¢)  within 5¢  within 1¢ | A2→D3 switch (±50¢)")
        for ((hop, confirm) in listOf(2048 to 140, 2048 to 110, 1024 to 110, 512 to 110, 256 to 110, 512 to 0)) {
            fun engine() = TunerEngine(Yin(sr, 4096), hop = hop, confirmSpanMillis = confirm)
            val pluck = Signals.guitarLike(e2, sr, sr)
            val note = latency(engine(), silence, pluck) { abs(cents(it, e2)) < 50 }
            val c5 = latency(engine(), silence, pluck) { abs(cents(it, e2)) < 5 }
            val c1 = latency(engine(), silence, pluck) { abs(cents(it, e2)) < 1 }
            val switch = latency(
                engine(),
                Signals.sawtooth(a2, sr, sr / 2).map { it * 0.25f }.toFloatArray(),
                Signals.sawtooth(d3, sr, sr / 2),
            ) { abs(cents(it, d3)) < 50 }
            println("%-4d c%-3d| %26s %10s %10s | %s".format(hop, confirm, fmt(note), fmt(c5), fmt(c1), fmt(switch)))
        }
    }
}
