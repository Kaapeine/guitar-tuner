package com.vathsa.tuner.dsp

import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test

/** Not a pass/fail test: prints YIN's error stats on synthetic signals as a baseline. */
class YinBaselineReport {
    @Test
    fun `print baseline error`() {
        val sr = 48_000
        val n = 4096
        val yin = Yin(sr, n)
        val freqs = (Note.parse("C2").midi..Note.parse("E5").midi).flatMap { m ->
            listOf(-23.0, 0.0, 17.0).map { c -> Note(m).frequency() * 2.0.pow(c / 1200) }
        }
        val kinds: Map<String, (Double) -> FloatArray> = mapOf(
            "sine" to { f -> Signals.sine(f, sr, n) },
            "sawtooth" to { f -> Signals.sawtooth(f, sr, n) },
            "guitarLike" to { f -> Signals.guitarLike(f, sr, n) },
            "guitarLike+20dB" to { f -> Signals.addNoise(Signals.guitarLike(f, sr, n), 20.0) },
            "guitarLike+10dB" to { f -> Signals.addNoise(Signals.guitarLike(f, sr, n), 10.0) },
        )
        var nanos = 0L
        var calls = 0
        println("%-16s %8s %10s %10s %8s".format("signal", "misses", "mean|c|", "max|c|", "octErr"))
        for ((name, gen) in kinds) {
            val errs = mutableListOf<Double>()
            var misses = 0
            var octave = 0
            for (f in freqs) {
                val sig = gen(f)
                val t0 = System.nanoTime()
                val r = yin.detect(sig)
                nanos += System.nanoTime() - t0; calls++
                if (r == null) { misses++; continue }
                val c = cents(r.frequencyHz, f)
                if (abs(c) > 600) octave++ else errs += abs(c)
            }
            println(
                "%-16s %8d %10.4f %10.4f %8d".format(
                    name, misses, errs.average(), errs.maxOrNull() ?: Double.NaN, octave,
                ),
            )
        }
        println("frames=${freqs.size} per signal, avg detect time %.3f ms (JVM, desktop)".format(nanos / 1e6 / calls))
    }
}
