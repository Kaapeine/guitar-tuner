package com.vathsa.tuner.dsp

import kotlin.test.Test

/**
 * Rough per-frame timing for [Yin] on the desktop JVM. Not a correctness test; it just prints.
 * Run: ./gradlew :dsp:test --tests '*YinBenchmark*' --rerun
 */
class YinBenchmark {
    private fun time(label: String, sampleRate: Int, frameSize: Int, make: () -> Yin) {
        val yin = make()
        val frames = listOf(82.41, 110.0, 146.83, 196.0, 246.94, 329.63)
            .map { Signals.guitarLike(it, sampleRate, frameSize) }

        // Warm up so the JIT has compiled the hot loops before we measure.
        repeat(2_000) { yin.detect(frames[it % frames.size]) }

        val runs = 5_000
        val times = LongArray(runs)
        var sink = 0.0
        for (i in 0 until runs) {
            val t0 = System.nanoTime()
            sink += yin.detect(frames[i % frames.size])?.frequencyHz ?: 0.0
            times[i] = System.nanoTime() - t0
        }
        times.sort()
        fun ms(ns: Long) = "%.3f ms".format(ns / 1e6)
        println(
            "%-18s median %s, p95 %s, max %s [%.0f]".format(
                label, ms(times[runs / 2]), ms(times[runs * 95 / 100]), ms(times.last()), sink,
            ),
        )
    }

    @Test
    fun timePerFrame() {
        val sr = 48_000
        time("direct guitar", sr, 4096) { Yin(sr, 4096, difference = DirectDifference) }
        time("fft guitar", sr, 4096) { Yin(sr, 4096) }
        time("direct bass", sr, 4096) { Yin(sr, 4096, minFrequencyHz = 28.0, maxFrequencyHz = 700.0, octaveDownMinHz = 28.0, difference = DirectDifference) }
        time("fft bass", sr, 4096) { Instrument.Bass.detector(sr, 4096) }
    }
}
