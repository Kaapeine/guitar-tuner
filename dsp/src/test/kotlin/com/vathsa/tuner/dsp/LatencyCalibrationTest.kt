package com.vathsa.tuner.dsp

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LatencyCalibrationTest {
    private val sr = 48_000
    private val plan = LatencyCalibration.plan(sr)

    /** What the mic would capture: the stimulus delayed by [lag], scaled, plus noise and echoes. */
    private fun capture(
        lag: Int,
        gain: Float = 0.1f,
        noise: Float = 0.005f,
        echoes: List<Pair<Int, Float>> = emptyList(),
        seed: Int = 1,
    ): FloatArray {
        val r = Random(seed)
        val out = FloatArray(plan.captureFrames) { (r.nextFloat() * 2 - 1) * noise }
        for ((extra, g) in listOf(0 to gain) + echoes) {
            for (i in plan.stimulus.indices) {
                val j = i + lag + extra
                if (j < out.size) out[j] += plan.stimulus[i] * g
            }
        }
        return out
    }

    @Test
    fun findsExactLag() {
        for (lag in listOf(0, 1, 480, 960, 4_321, 14_400, plan.maxLagFrames)) {
            val res = LatencyCalibration.estimate(capture(lag), plan)
            assertIs<LatencyCalibration.Result.Measured>(res, "lag=$lag")
            assertEquals(lag, res.lagFrames, "lag=$lag")
        }
    }

    @Test
    fun invertedPolarityStillMatches() {
        val res = LatencyCalibration.estimate(capture(960, gain = -0.1f), plan)
        assertIs<LatencyCalibration.Result.Measured>(res)
        assertEquals(960, res.lagFrames)
    }

    @Test
    fun quieterEchoDoesNotWin() {
        // A room reflection 3 ms later at half the level.
        val res = LatencyCalibration.estimate(capture(1_000, echoes = listOf(144 to 0.05f)), plan)
        assertIs<LatencyCalibration.Result.Measured>(res)
        assertEquals(1_000, res.lagFrames)
    }

    @Test
    fun silenceIsNotHeard() {
        val res = LatencyCalibration.estimate(capture(960, gain = 0f), plan)
        assertIs<LatencyCalibration.Result.NotHeard>(res)
    }

    @Test
    fun noiseAloneIsNeverMeasured() {
        for (seed in 1..20) {
            val res = LatencyCalibration.estimate(capture(960, gain = 0f, noise = 0.05f, seed = seed), plan)
            assertIs<LatencyCalibration.Result.NotHeard>(res, "seed=$seed")
        }
    }

    @Test
    fun quietChirpInNoiseIsFound() {
        // Chirp peak 0.01 (−40 dBFS) under noise of ±0.01.
        val res = LatencyCalibration.estimate(capture(2_000, gain = 0.02f, noise = 0.01f), plan)
        assertIs<LatencyCalibration.Result.Measured>(res)
        assertEquals(2_000, res.lagFrames)
    }

    @Test
    fun milliseconds() {
        val res = LatencyCalibration.estimate(capture(960), plan) as LatencyCalibration.Result.Measured
        assertEquals(20.0, res.ms, 1e-9)
    }
}
