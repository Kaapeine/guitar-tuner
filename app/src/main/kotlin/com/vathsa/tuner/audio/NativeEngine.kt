package com.vathsa.tuner.audio

/**
 * The native (C++/Oboe) full-duplex audio engine: mic in and audio out in one callback, so
 * anything that must line up with what's playing (monitoring, recording, song playback) is
 * sample-aligned. See app/src/main/cpp/Engine.h.
 *
 * One engine per process.
 */
object NativeEngine {
    init {
        System.loadLibrary("tunerengine")
    }

    /** Oboe/AAudio input presets (AAUDIO_INPUT_PRESET_*) offered for comparison. */
    enum class InputPreset(val id: Int, val label: String, val short: String) {
        Unprocessed(9, "Unprocessed", "Raw"),
        VoicePerformance(10, "Voice performance", "Perform"),
        VoiceRecognition(6, "Voice recognition", "Recognise"),
    }

    /**
     * Stream facts for the diagnostics section. Latencies are AAudio's own estimates from stream
     * timestamps (null when unavailable); the measured round trip comes from calibration.
     */
    data class Info(
        val sampleRate: Int,
        val audioApi: Int,
        val outFramesPerBurst: Int,
        val outBufferSize: Int,
        val outBufferCapacity: Int,
        val outChannels: Int,
        val outExclusive: Boolean,
        val outLowLatency: Boolean,
        val outMMap: Boolean,
        val inFramesPerBurst: Int,
        val inExclusive: Boolean,
        val inLowLatency: Boolean,
        val inMMap: Boolean,
        val outXRuns: Int,
        val inXRuns: Int,
        val inputShortCallbacks: Long,
        val outLatencyMs: Double?,
        val inLatencyMs: Double?,
        val restarts: Long,
        val outDeviceId: Int,
        val inDeviceId: Int,
        val inputPreset: Int,
    ) {
        val apiName get() = when (audioApi) { 1 -> "OpenSL ES"; 2 -> "AAudio"; else -> "?" }

        companion object {
            /** Same order as nativeInfo in jni.cpp. */
            fun from(v: LongArray): Info {
                fun ms(us: Long) = if (us < 0) null else us / 1000.0
                return Info(
                    sampleRate = v[0].toInt(), audioApi = v[1].toInt(),
                    outFramesPerBurst = v[2].toInt(), outBufferSize = v[3].toInt(),
                    outBufferCapacity = v[4].toInt(), outChannels = v[5].toInt(),
                    outExclusive = v[6] != 0L, outLowLatency = v[7] != 0L, outMMap = v[8] != 0L,
                    inFramesPerBurst = v[9].toInt(), inExclusive = v[10] != 0L,
                    inLowLatency = v[11] != 0L, inMMap = v[12] != 0L,
                    outXRuns = v[13].toInt(), inXRuns = v[14].toInt(), inputShortCallbacks = v[15],
                    outLatencyMs = ms(v[16]), inLatencyMs = ms(v[17]),
                    restarts = v[18], outDeviceId = v[19].toInt(), inDeviceId = v[20].toInt(),
                    inputPreset = v[21].toInt(),
                )
            }
        }
    }

    /**
     * With [mic] false it only plays; true needs RECORD_AUDIO.
     * @return null on success, else Oboe's error code.
     */
    fun start(preset: InputPreset, bufferBursts: Int, mic: Boolean): Int? =
        nativeStart(preset.id, bufferBursts, mic).takeIf { it != 0 }

    fun stop() = nativeStop()
    val running: Boolean get() = nativeIsRunning()
    fun setMonitor(enabled: Boolean, gain: Float) = nativeSetMonitor(enabled, gain)
    fun takeInputPeak(): Float = nativeTakeInputPeak()
    fun info(): Info = Info.from(nativeInfo())

    /** Plays [stimulus] while capturing [captureFrames] of input; false if not running. */
    fun startCalibration(stimulus: FloatArray, captureFrames: Int): Boolean =
        nativeStartCalibration(stimulus, captureFrames)

    /** The capture once complete, else null. */
    fun takeCalibrationCapture(): FloatArray? = nativeTakeCalibrationCapture()

    /** Every stream runs at this rate; songs are stored at it (Engine::kSampleRate). */
    const val SAMPLE_RATE = 48_000

    /**
     * Loads raw 16-bit stereo PCM at [SAMPLE_RATE] (see SongLibrary), paused at the start.
     * Blocks while reading the file: call off the main thread. Returns frames, or null.
     */
    fun loadSong(path: String): Long? = nativeLoadSong(path).takeIf { it >= 0 }

    fun unloadSong() = nativeUnloadSong()
    fun setPlaying(playing: Boolean) = nativeSetPlaying(playing)
    fun seek(frame: Long) = nativeSeek(frame)

    /** Loops [a, b) while [on] (and b > a). */
    fun setLoop(a: Long, b: Long, on: Boolean) = nativeSetLoop(a, b, on)
    fun setTranspose(semitones: Float) = nativeSetTranspose(semitones)
    fun setSongGain(gain: Float) = nativeSetSongGain(gain)

    /**
     * [readPos] is where the player reads the song; [heardPos] is what's leaving the speaker
     * now (minus transpose processing and the stream's reported output latency).
     */
    data class PlayerState(val frames: Long, val playing: Boolean, val readPos: Long, val heardPos: Long)

    fun playerState(): PlayerState = nativePlayerState().let { PlayerState(it[0], it[1] != 0L, it[2], it[3]) }

    /** Loads a recorded take (raw 16-bit mono) whose first frame sits at song frame [start]. */
    fun loadTake(path: String, start: Long): Long? = nativeLoadTake(path, start).takeIf { it >= 0 }
    fun unloadTake() = nativeUnloadTake()
    fun setTakeGain(gain: Float) = nativeSetTakeGain(gain)

    /**
     * Loads parts separated out of the song (raw PCM like the song's, same length), replacing
     * any loaded before; an empty list unloads them. Blocks: call off the main thread.
     */
    fun loadStems(paths: List<String>): Boolean = nativeLoadStems(paths.toTypedArray())

    /** Gain of each loaded stem, in load order, and of [rest]: the song minus its stems. */
    fun setStemMix(rest: Float, gains: FloatArray) = nativeSetStemMix(rest, gains)

    /** Why a take ended (Engine::RecEnd). */
    enum class RecEnd { None, Jump, Stopped, Overflow }

    /**
     * Input frame j of the take was captured while song frame (startSong + j − L) was being
     * heard, L being the round-trip latency in frames.
     */
    data class RecState(val armed: Boolean, val active: Boolean, val startSong: Long, val frames: Long, val end: RecEnd)

    /** Arms recording: it starts with the next callback that plays the song. */
    fun setRecordArmed(armed: Boolean) = nativeSetRecordArmed(armed)
    fun recState(): RecState = nativeRecState().let {
        RecState(it[0] != 0L, it[1] != 0L, it[2], it[3], RecEnd.entries.getOrElse(it[4].toInt()) { RecEnd.None })
    }

    /** Moves recorded frames into [dst]; returns how many. */
    fun readRecorded(dst: FloatArray): Int = nativeReadRecorded(dst)

    private external fun nativeLoadStems(paths: Array<String>): Boolean
    private external fun nativeSetStemMix(rest: Float, gains: FloatArray)
    private external fun nativeLoadTake(path: String, start: Long): Long
    private external fun nativeUnloadTake()
    private external fun nativeSetTakeGain(gain: Float)
    private external fun nativeSetRecordArmed(armed: Boolean)
    private external fun nativeRecState(): LongArray
    private external fun nativeReadRecorded(dst: FloatArray): Int
    private external fun nativeLoadSong(path: String): Long
    private external fun nativeUnloadSong()
    private external fun nativeSetPlaying(playing: Boolean)
    private external fun nativeSeek(frame: Long)
    private external fun nativeSetLoop(a: Long, b: Long, on: Boolean)
    private external fun nativeSetTranspose(semitones: Float)
    private external fun nativeSetSongGain(gain: Float)
    private external fun nativePlayerState(): LongArray
    private external fun nativeStart(inputPreset: Int, bufferBursts: Int, input: Boolean): Int
    private external fun nativeStop()
    private external fun nativeIsRunning(): Boolean
    private external fun nativeSetMonitor(enabled: Boolean, gain: Float)
    private external fun nativeTakeInputPeak(): Float
    private external fun nativeInfo(): LongArray
    private external fun nativeStartCalibration(stimulus: FloatArray, captureFrames: Int): Boolean
    private external fun nativeTakeCalibrationCapture(): FloatArray?
}
