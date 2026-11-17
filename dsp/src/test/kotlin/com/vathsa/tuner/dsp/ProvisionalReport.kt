package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test

/**
 * Prints, per provisional span: how soon a provisional note appears, and how many
 * false provisional frames clicks, voices and real clips produce. Not pass/fail.
 * Run: ./gradlew :dsp:test --tests '*ProvisionalReport*' --rerun
 */
class ProvisionalReport {
    private val sr = 48_000

    private fun engine(span: Int?) = TunerEngine(Yin(sr, 4096), provisionalSpanMillis = span)

    private fun feed(e: TunerEngine, x: FloatArray): List<TunerEngine.Update> =
        x.toList().chunked(512).flatMap { e.process(it.toFloatArray()) }

    private fun click() = Signals.sine(1271.0, sr, 400).map { it * 3f }.toFloatArray()

    private fun glide(fromHz: Double, centsPerSecond: Double, seconds: Double): FloatArray {
        val n = (sr * seconds).toInt()
        var phase = 0.0
        return FloatArray(n) { i ->
            val f = fromHz * Math.pow(2.0, centsPerSecond * i / sr / 1200)
            phase += 2 * Math.PI * f / sr
            (0.3 * (sin(phase) + 0.5 * sin(2 * phase) + 0.3 * sin(3 * phase))).toFloat()
        }
    }

    /** ms from the start of [after] to the first provisional (or confirmed) reading near [hz]. */
    private fun firstShown(span: Int?, before: FloatArray, after: FloatArray, hz: Double): Double? {
        val e = engine(span)
        feed(e, before)
        val ups = feed(e, after)
        val i = ups.indexOfFirst { u ->
            val f = u.provisionalHz ?: u.frequencyHz
            f != null && abs(cents(f, hz)) < 50
        }
        return if (i < 0) null else (i + 1) * e.hop * 1000.0 / sr
    }

    /** Number of provisional frames whose note isn't [want] (or any, if want is null). */
    private fun falseProvisional(span: Int?, x: FloatArray, want: String?, filter: (Double) -> Boolean = { true }): Int =
        feed(engine(span), x).mapNotNull { it.provisionalHz }.filter(filter)
            .count { want == null || nearestNote(it).note.toString() != want }

    @Test
    fun report() {
        val e2 = Note.parse("E2").frequency()
        val a2 = Note.parse("A2").frequency()
        val d3 = Note.parse("D3").frequency()
        val silence = FloatArray(sr / 2)
        val clickInSilence = silence + click() + FloatArray(sr)
        val voices = listOf(400.0, -400.0, 600.0).map { silence + glide(180.0, it, 0.6) + silence }
        // Near a string of the selected tuning (±100 cents): what tuning mode would show.
        val nearStandard = { f: Double -> Tunings.Standard.strings.any { abs(cents(f, it.frequency())) < 100 } }
        val clips = mapOf("B3.wav" to "B3", "dropd-D2-a.wav" to "D2", "dropd-D2-ringout.wav" to "D2", "G3.wav" to "G3", "A2.wav" to "A2")

        println("span | E2 shown  A2→D3 | click  voices (any / near string) | wrong on real clips")
        for (span in listOf(null, 20, 30, 50, 80)) {
            val pluck = firstShown(span, silence, Signals.guitarLike(e2, sr, sr), e2)
            val switch = firstShown(
                span,
                Signals.sawtooth(a2, sr, sr / 2).map { it * 0.25f }.toFloatArray(),
                Signals.sawtooth(d3, sr, sr / 2),
                d3,
            )
            val clicks = falseProvisional(span, clickInSilence, null)
            val voiceAny = voices.sumOf { falseProvisional(span, it, null) }
            val voiceNear = voices.sumOf { falseProvisional(span, it, null, nearStandard) }
            val wrong = clips.entries.joinToString(" ") { (f, n) -> "${f.substringBefore(".wav")}=${falseProvisional(span, Wav.resource(f).samples, n)}" }
            println(
                "%-4s | %6.0f ms %6.0f ms | %5d  %6d / %-6d | %s".format(
                    span?.toString() ?: "off", pluck ?: -1.0, switch ?: -1.0, clicks, voiceAny, voiceNear, wrong,
                ),
            )
        }
        println("(one frame = 10.7 ms)")
    }
}
