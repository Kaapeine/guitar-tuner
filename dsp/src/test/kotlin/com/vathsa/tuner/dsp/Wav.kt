package com.vathsa.tuner.dsp

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Minimal reader for the app's debug clips: mono 16-bit PCM WAV. */
class Wav(val sampleRate: Int, val samples: FloatArray) {
    companion object {
        fun read(file: File): Wav {
            val b = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            require(String(ByteArray(4).also { b.get(it) }) == "RIFF") { "not RIFF: $file" }
            b.int
            require(String(ByteArray(4).also { b.get(it) }) == "WAVE") { "not WAVE: $file" }
            var rate = 0
            var bits = 0
            var channels = 0
            while (b.remaining() >= 8) {
                val id = String(ByteArray(4).also { b.get(it) })
                val size = b.int
                if (id == "fmt ") {
                    val start = b.position()
                    require(b.short.toInt() == 1) { "only PCM supported" }
                    channels = b.short.toInt()
                    rate = b.int
                    b.int; b.short
                    bits = b.short.toInt()
                    b.position(start + size)
                } else if (id == "data") {
                    require(bits == 16 && channels == 1) { "need mono 16-bit, got ${channels}ch ${bits}bit" }
                    val n = size / 2
                    return Wav(rate, FloatArray(n) { b.short / 32768f })
                } else {
                    b.position(b.position() + size)
                }
            }
            error("no data chunk in $file")
        }

        fun resource(name: String): Wav =
            read(File(Wav::class.java.getResource("/recordings/$name")!!.toURI()))

        fun resources(): List<String> =
            File(Wav::class.java.getResource("/recordings")!!.toURI()).list()!!.filter { it.endsWith(".wav") }.sorted()
    }
}
