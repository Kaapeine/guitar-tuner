package com.vathsa.tuner.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.vathsa.tuner.dsp.MetronomeRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Plays [MetronomeRenderer] output through an [AudioTrack] on its own audio-priority thread.
 *
 * Timing comes from the renderer placing clicks at exact sample positions; the thread only
 * has to keep the track's buffer from running dry, so scheduling jitter can't move a click.
 *
 * Takes transient audio focus while playing: other players (Spotify, YouTube) pause and can
 * resume afterwards. Losing focus (a call, another app starting playback) stops the metronome.
 * With [ignoreAudioFocus] it skips that and simply plays alongside whatever else is playing.
 */
class MetronomePlayer(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    val sampleRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)

    /** Read at [start]. */
    @Volatile var ignoreAudioFocus = false

    /** Added to the output delay when working out what's being heard (see [position]). */
    @Volatile var latencyMs = 0

    /** Where playback is, as heard: [frame] since [start], and the last beat at or before it. */
    data class Position(val frame: Long, val beat: MetronomeRenderer.Beat?)

    /** Tempo and bar length can be changed at any time, including while playing. */
    val renderer = MetronomeRenderer(sampleRate)

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA) // media volume keys control it
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
        }
        .build()

    @Volatile private var running = false
    private var holdsFocus = false
    @Volatile private var track: AudioTrack? = null
    private var thread: Thread? = null

    /** Recent beats in render order, for mapping "what the speaker is playing now" to a beat. */
    private val beats = ArrayDeque<MetronomeRenderer.Beat>()

    /** Starts playing; the first beat sounds [firstBeatDelayFrames] in. */
    fun start(firstBeatDelayFrames: Double = 0.0) {
        if (running) return
        holdsFocus = !ignoreAudioFocus
        if (holdsFocus && audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.i(TAG, "Metronome: audio focus denied (e.g. during a call)")
            return
        }
        renderer.reset(firstBeatDelayFrames)
        synchronized(beats) { beats.clear() }
        running = true
        _playing.value = true
        thread = Thread(::loop, "metronome").apply { start() }
    }

    fun stop() {
        if (!running) return
        running = false
        thread?.join()
        thread = null
        if (holdsFocus) audioManager.abandonAudioFocusRequest(focusRequest)
        _playing.value = false
    }

    /**
     * What the listener is hearing now, or null when not playing. Uses the track's timestamp
     * (frame position at a known time, so it accounts for the output latency) when
     * available, else the playback head position; then applies [latencyMs].
     */
    fun position(): Position? {
        val t = track ?: return null
        val ts = AudioTimestamp()
        val raw = if (t.getTimestamp(ts)) {
            ts.framePosition + (System.nanoTime() - ts.nanoTime) * sampleRate / 1_000_000_000
        } else {
            t.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
        }
        val heard = raw - latencyMs.toLong() * sampleRate / 1000
        val beat = synchronized(beats) { beats.lastOrNull { it.frame <= heard } }
        return Position(heard, beat)
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBytes = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            // Twice the minimum: a little slack against underruns, still low latency.
            .setBufferSizeInBytes(minBytes * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        // Small chunks so tempo changes are heard within a few milliseconds.
        val chunk = FloatArray(256)
        try {
            t.play()
            track = t
            while (running) {
                renderer.render(chunk) { b ->
                    synchronized(beats) {
                        beats.addLast(b)
                        if (beats.size > 32) beats.removeFirst()
                    }
                }
                t.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Metronome audio failed", e)
            running = false
            _playing.value = false
        } finally {
            track = null
            runCatching { t.pause(); t.flush() }
            t.release()
        }
    }

    private companion object {
        const val TAG = "Tuner"
    }
}
