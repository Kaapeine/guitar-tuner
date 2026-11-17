package com.vathsa.tuner.dsp

/**
 * Which instrument is being tuned, and so which pitches the detector may report.
 * A tight range is the cheapest octave-error fix there is: a pitch outside it can't be
 * picked, so YIN can't, say, read a ukulele's C4 as C3.
 *
 * @property minHz lowest fundamental searched. Must sit below the lowest string even when
 *   it's tuned well flat, since that's exactly when someone needs the tuner.
 * @property maxHz highest fundamental searched (covers fretted notes and harmonics).
 * @property octaveDownMinHz [Yin]'s octave guard never switches down to a pitch below this.
 */
enum class Instrument(val label: String, val minHz: Double, val maxHz: Double, val octaveDownMinHz: Double) {
    /** Lowest preset is C2 (65.4 Hz). The 60 Hz guard stops a speaker-played A2 reading as A1. */
    Guitar("Guitar", minHz = 50.0, maxHz = 1400.0, octaveDownMinHz = 60.0),

    /**
     * Low B is B0 (30.9 Hz at A4 = 440, 29.1 Hz at A4 = 415). 26 Hz leaves ≥ 190 cents
     * below it at any A4 setting. Needs frameSize ≥ 2·48000/26 + 1 = 3693 samples at 48 kHz.
     */
    Bass("Bass", minHz = 26.0, maxHz = 700.0, octaveDownMinHz = 26.0),

    /** Lowest preset is the baritone's D3 (146.8 Hz); 120 Hz leaves about 350 cents below it. */
    Ukulele("Ukulele", minHz = 120.0, maxHz = 1400.0, octaveDownMinHz = 120.0);

    fun detector(sampleRate: Int, frameSize: Int) = Yin(
        sampleRate,
        frameSize,
        minFrequencyHz = minHz,
        maxFrequencyHz = maxHz,
        octaveDownMinHz = octaveDownMinHz,
    )
}
