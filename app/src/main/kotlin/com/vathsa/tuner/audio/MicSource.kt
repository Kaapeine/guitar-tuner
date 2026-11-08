package com.vathsa.tuner.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlin.math.max

/** A chunk of mono float samples in −1..1. */
class AudioChunk(val sampleRate: Int, val samples: FloatArray, val count: Int)

/**
 * Streams mic audio while collected; the mic is released when collection stops.
 *
 * Prefers the UNPROCESSED source (no AGC, noise suppression or EQ, which all
 * distort pitch), falling back to VOICE_RECOGNITION, the least-processed
 * source every device must support.
 */
class MicSource(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)

    val audioSource: Int =
        if (audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") {
            MediaRecorder.AudioSource.UNPROCESSED
        } else {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        }

    /** Caller must hold RECORD_AUDIO; the ViewModel only collects after it's granted. */
    @SuppressLint("MissingPermission")
    fun chunks(chunkSize: Int = 1024): Flow<AudioChunk> = flow {
        val record = openRecord(chunkSize)
        val sampleRate = record.sampleRate
        Log.i(TAG, "Recording at $sampleRate Hz, source=$audioSource")
        try {
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "Microphone is busy (another app may be using it)"
            }
            while (currentCoroutineContext().isActive) {
                // Fresh array per chunk: downstream runs on another thread.
                val buf = FloatArray(chunkSize)
                val n = record.read(buf, 0, chunkSize, AudioRecord.READ_BLOCKING)
                if (n < 0) error("AudioRecord.read failed: $n")
                if (n > 0) emit(AudioChunk(sampleRate, buf, n))
            }
        } finally {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            record.release()
            Log.i(TAG, "Microphone released")
        }
    }.flowOn(Dispatchers.IO)

    @SuppressLint("MissingPermission")
    private fun openRecord(chunkSize: Int): AudioRecord {
        for (rate in SAMPLE_RATES) {
            val minBuf = AudioRecord.getMinBufferSize(rate, CHANNEL, ENCODING)
            if (minBuf <= 0) continue
            val record = AudioRecord.Builder()
                .setAudioSource(audioSource)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(CHANNEL)
                        .setEncoding(ENCODING)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuf, chunkSize * Float.SIZE_BYTES * 4))
                .build()
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            record.release()
        }
        error("Couldn't open the microphone at any of $SAMPLE_RATES Hz")
    }

    private companion object {
        const val TAG = "MicSource"
        val SAMPLE_RATES = listOf(48_000, 44_100)
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_FLOAT
    }
}
