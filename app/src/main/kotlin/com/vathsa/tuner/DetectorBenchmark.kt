package com.vathsa.tuner

import android.util.Log
import com.vathsa.tuner.dsp.DifferenceFunction
import com.vathsa.tuner.dsp.DirectDifference
import com.vathsa.tuner.dsp.FftDifference
import com.vathsa.tuner.dsp.Yin
import kotlin.math.PI
import kotlin.math.sin

/**
 * On-device timing of [Yin.detect] for each [DifferenceFunction], logged to tag `Tuner`.
 * Uses synthetic guitar-ish frames so runs are repeatable. Trigger from adb (app open):
 * `adb shell am start -n <package>/com.vathsa.tuner.MainActivity --ez bench true`
 *
 * Time it in the `benchmark` build type: debuggable builds run noticeably slower on ART,
 * and their native code is whatever CMake's debug flags give.
 */
object DetectorBenchmark {
    private const val TAG = "Tuner"

    /** Implementations to compare. Add FftDifference / NativeDifference here as they land. */
    private fun candidates(): List<Pair<String, () -> DifferenceFunction>> = listOf(
        "direct" to { DirectDifference },
        "fft" to { FftDifference() },
    )

    fun run(sampleRate: Int = 48_000, frameSize: Int = 4096, warmup: Int = 300, runs: Int = 1000) {
        val frames = listOf(82.41, 110.0, 146.83, 196.0, 246.94, 329.63).map { guitarLike(it, sampleRate, frameSize) }
        val hopBudgetMs = frameSize / 8 * 1000.0 / sampleRate
        Log.i(TAG, "bench: ${Build.describe()}, frame $frameSize @ $sampleRate Hz, hop budget %.1f ms".format(hopBudgetMs))

        for ((name, make) in candidates()) {
            val yin = Yin(sampleRate, frameSize, difference = make())
            var sink = 0.0
            repeat(warmup) { sink += yin.detect(frames[it % frames.size])?.frequencyHz ?: 0.0 }
            val times = LongArray(runs)
            for (i in 0 until runs) {
                val t0 = System.nanoTime()
                sink += yin.detect(frames[i % frames.size])?.frequencyHz ?: 0.0
                times[i] = System.nanoTime() - t0
            }
            times.sort()
            fun ms(ns: Long) = "%.3f".format(ns / 1e6)
            Log.i(
                TAG,
                "bench $name: median ${ms(times[runs / 2])} ms, p95 ${ms(times[runs * 95 / 100])} ms, " +
                    "max ${ms(times.last())} ms (sink ${sink.toInt()})",
            )
        }
    }

    /** Fundamental weaker than the 2nd harmonic, like a low string on a phone mic. */
    private fun guitarLike(freq: Double, sampleRate: Int, n: Int): FloatArray {
        val amps = doubleArrayOf(0.35, 1.0, 0.7, 0.5, 0.35, 0.25, 0.15, 0.1)
        return FloatArray(n) { i ->
            var v = 0.0
            for (k in amps.indices) {
                val f = freq * (k + 1)
                if (f < sampleRate / 2.0) v += amps[k] * sin(2 * PI * f * i / sampleRate + k)
            }
            (0.2 * v).toFloat()
        }
    }

    private object Build {
        fun describe() = "${android.os.Build.MODEL}, ${BuildConfig.BUILD_TYPE}"
    }
}
