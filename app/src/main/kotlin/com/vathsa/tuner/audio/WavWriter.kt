package com.vathsa.tuner.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Writes mono 16-bit PCM WAV. Debug-only: used to capture real strings as test fixtures. */
object WavWriter {
    fun write(file: File, samples: FloatArray, count: Int, sampleRate: Int) {
        val dataBytes = count * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()).putInt(16)
            .putShort(1) // PCM
            .putShort(1) // mono
            .putInt(sampleRate)
            .putInt(sampleRate * 2) // byte rate
            .putShort(2) // block align
            .putShort(16) // bits per sample
        buf.put("data".toByteArray()).putInt(dataBytes)
        for (i in 0 until count) {
            buf.putShort((samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
        }
        file.parentFile?.mkdirs()
        file.writeBytes(buf.array())
    }
}
