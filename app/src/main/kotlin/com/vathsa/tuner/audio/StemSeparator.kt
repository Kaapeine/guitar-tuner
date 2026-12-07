package com.vathsa.tuner.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Build
import android.os.Process
import com.vathsa.tuner.dsp.Resampler
import com.vathsa.tuner.dsp.SegmentJoiner
import com.vathsa.tuner.dsp.Stem
import com.vathsa.tuner.dsp.StemIstft
import com.vathsa.tuner.dsp.StemModelSpec
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/**
 * Splits one song into stems with Demucs (htdemucs_6s) on ONNX Runtime. Slow (minutes) and big
 * (~1.1 GB while it runs), so StemService runs it.
 *
 * Work in progress lives in [workDir], so a stopped job carries on from the last finished segment:
 *  - `mix44.pcm`: the song at the model's 44.1 kHz.
 *  - `<stem>.pcm`: each wanted stem at 44.1 kHz, as far as it's got.
 *  - `job.json`: which stems, and how many segments are done.
 * All are 16-bit stereo PCM. At the end the stems are resampled to the engine's rate, cut to the
 * song's exact length, and moved to [output].
 */
class StemSeparator(
    private val song: File,
    private val songFrames: Long,
    private val workDir: File,
    private val stems: List<Stem>,
    private val output: (Stem) -> File,
) {
    enum class Phase { Preparing, Separating, Saving }

    /** [done] of [total] segments are finished; [ranNow] of them in this run. */
    data class Progress(val phase: Phase, val done: Int, val total: Int, val ranNow: Int)

    data class Saved(val stems: List<Stem>, val done: Int, val total: Int)

    private val mix = File(workDir, "mix44.pcm")
    private fun part(s: Stem) = File(workDir, "${s.name.lowercase()}.pcm")

    /**
     * [checkpoint] is called between segments: it can wait (too hot) or throw to stop.
     */
    suspend fun run(model: File, checkpoint: suspend () -> Unit, onProgress: (Progress) -> Unit) {
        require(stems.isNotEmpty())
        var done = load(workDir)?.takeIf { it.stems == stems }?.done ?: run {
            workDir.deleteRecursively()
            0
        }
        workDir.mkdirs()
        if (workDir.usableSpace < bytesNeeded()) throw IOException("Not enough storage: needs ${bytesNeeded() / 1_000_000} MB free")
        onProgress(Progress(Phase.Preparing, done, StemModelSpec.segments(frames44()), 0))
        if (!mix.exists()) {
            val tmp = File(workDir, "mix44.tmp")
            resample(song, tmp, NativeEngine.SAMPLE_RATE, StemModelSpec.SAMPLE_RATE, null, checkpoint)
            rename(tmp, mix)
        }
        val frames = mix.length() / FRAME_BYTES
        val total = StemModelSpec.segments(frames)
        done = done.coerceAtMost(stems.minOf { part(it).length() / FRAME_BYTES / StemModelSpec.HOP }.toInt())
            .let { if (load(workDir)?.done == total && stems.all { s -> part(s).length() == frames * FRAME_BYTES }) total else it }
        save(done, total)
        if (done < total) separate(model, frames, done, total, checkpoint, onProgress)
        onProgress(Progress(Phase.Saving, total, total, 0))
        for (s in stems) {
            val tmp = File(workDir, "${s.name.lowercase()}.48k.tmp")
            resample(part(s), tmp, StemModelSpec.SAMPLE_RATE, NativeEngine.SAMPLE_RATE, songFrames, checkpoint)
            rename(tmp, output(s))
        }
        workDir.deleteRecursively()
    }

    private suspend fun separate(
        model: File,
        frames: Long,
        from: Int,
        total: Int,
        checkpoint: suspend () -> Unit,
        onProgress: (Progress) -> Unit,
    ) {
        val input = floats(2 * StemModelSpec.SEGMENT)
        val specSize = 12 * StemModelSpec.BINS * StemModelSpec.SPEC_FRAMES
        val specRe = floats(specSize)
        val specIm = floats(specSize)
        val wave = floats(12 * StemModelSpec.SEGMENT)
        val istft = StemIstft()
        val joiner = SegmentJoiner(stems.size * 2)
        val segment = Array(stems.size * 2) { FloatArray(StemModelSpec.SEGMENT) }
        val bytes = ByteBuffer.allocate(StemModelSpec.SEGMENT * FRAME_BYTES).order(ByteOrder.LITTLE_ENDIAN)

        val env = OrtEnvironment.getEnvironment()
        val outs = stems.map { RandomAccessFile(part(it), "rw") }
        try {
            for (o in outs) o.setLength(from.toLong() * StemModelSpec.HOP * FRAME_BYTES)
            RandomAccessFile(mix, "r").use { src ->
                options().use { opts ->
                    env.createSession(model.path, opts).use { session ->
                        val specShape = longArrayOf(12, StemModelSpec.BINS.toLong(), StemModelSpec.SPEC_FRAMES.toLong())
                        val seg = StemModelSpec.SEGMENT.toLong()
                        OnnxTensor.createTensor(env, input, longArrayOf(1, 2, seg)).use { tIn ->
                            OnnxTensor.createTensor(env, specRe, specShape).use { tRe ->
                                OnnxTensor.createTensor(env, specIm, specShape).use { tIm ->
                                    OnnxTensor.createTensor(env, wave, longArrayOf(1, 6, 2, seg)).use { tWave ->
                                        val inputs = mapOf("mix" to tIn)
                                        // Written straight into our buffers, so runs don't allocate.
                                        val pinned = mapOf("spec_re" to tRe, "spec_im" to tIm, "wave" to tWave)
                                        fun runSegment(k: Int) {
                                            readSegment(src, k.toLong() * StemModelSpec.HOP, frames, bytes, input)
                                            session.run(inputs, pinned).close()
                                            stems.forEachIndexed { i, s ->
                                                for (c in 0..1) wave.duplicate().run {
                                                    position((s.ordinal * 2 + c) * StemModelSpec.SEGMENT)
                                                    get(segment[2 * i + c])
                                                }
                                                istft.addTo(specRe, specIm, s.ordinal, segment[2 * i], segment[2 * i + 1])
                                            }
                                            joiner.add(segment)
                                        }
                                        if (from > 0) {
                                            // Resuming: only the previous segment's overlapping tail is missing.
                                            checkpoint()
                                            runSegment(from - 1)
                                            joiner.advance()
                                        }
                                        for (k in from until total) {
                                            onProgress(Progress(Phase.Separating, k, total, k - from))
                                            checkpoint()
                                            runSegment(k)
                                            val start = k.toLong() * StemModelSpec.HOP
                                            val n = if (k == total - 1) (frames - start).toInt() else StemModelSpec.HOP
                                            outs.forEachIndexed { i, o ->
                                                bytes.clear()
                                                for (f in 0 until n) {
                                                    bytes.putShort(pcm16(joiner.value(2 * i, f)))
                                                    bytes.putShort(pcm16(joiner.value(2 * i + 1, f)))
                                                }
                                                o.seek(start * FRAME_BYTES)
                                                o.write(bytes.array(), 0, n * FRAME_BYTES)
                                            }
                                            joiner.advance()
                                            save(k + 1, total)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            for (o in outs) o.close()
        }
    }

    /**
     * Measured on the target phone: graph optimisation peaks at 4.7 GB on this model while
     * loading, and memory patterns add ~0.7 GB from the second run on; neither buys much speed.
     */
    private fun options() = OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
        setMemoryPatternOptimization(false)
        setIntraOpNumThreads(4)
    }

    /** One segment as planar floats; silence past the end of the song. */
    private fun readSegment(src: RandomAccessFile, at: Long, frames: Long, bytes: ByteBuffer, dst: FloatBuffer) {
        val n = (frames - at).coerceIn(0, StemModelSpec.SEGMENT.toLong()).toInt()
        src.seek(at * FRAME_BYTES)
        src.readFully(bytes.array(), 0, n * FRAME_BYTES)
        for (f in 0 until StemModelSpec.SEGMENT) {
            dst.put(f, if (f < n) bytes.getShort(f * FRAME_BYTES) / 32768f else 0f)
            dst.put(StemModelSpec.SEGMENT + f, if (f < n) bytes.getShort(f * FRAME_BYTES + 2) / 32768f else 0f)
        }
    }

    /** Resamples a stereo PCM file, then cuts or pads it with silence to [exactFrames]. */
    private suspend fun resample(src: File, dst: File, inRate: Int, outRate: Int, exactFrames: Long?, checkpoint: suspend () -> Unit) {
        val buf = ByteArray(8192 * FRAME_BYTES)
        val inBytes = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val x = FloatArray(8192 * 2)
        val resampler = Resampler(inRate, outRate, 2)
        var written = 0L
        BufferedOutputStream(FileOutputStream(dst), 1 shl 16).use { out ->
            var ob = ByteArray(0)
            fun emit(y: FloatArray, n0: Int) {
                val n = if (exactFrames == null) n0 else minOf(n0.toLong(), exactFrames - written).toInt()
                if (ob.size < n * FRAME_BYTES) ob = ByteArray(n * FRAME_BYTES)
                val b = ByteBuffer.wrap(ob).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until n * 2) b.putShort(pcm16(y[i]))
                out.write(ob, 0, n * FRAME_BYTES)
                written += n
            }
            BufferedInputStream(FileInputStream(src), 1 shl 16).use { input ->
                var chunks = 0
                while (true) {
                    if (chunks++ % 64 == 0) checkpoint()
                    var got = 0
                    while (got < buf.size) {
                        val r = input.read(buf, got, buf.size - got)
                        if (r < 0) break
                        got += r
                    }
                    val n = got / FRAME_BYTES
                    if (n == 0) break
                    for (i in 0 until n * 2) x[i] = inBytes.getShort(i * 2) / 32768f
                    resampler.process(x, n, ::emit)
                }
            }
            resampler.flush(::emit)
            if (exactFrames != null) {
                val silence = ByteArray(4096)
                var left = (exactFrames - written) * FRAME_BYTES
                while (left > 0) {
                    val n = minOf(left, silence.size.toLong()).toInt()
                    out.write(silence, 0, n)
                    left -= n
                }
            }
        }
    }

    private fun frames44() = songFrames * StemModelSpec.SAMPLE_RATE / NativeEngine.SAMPLE_RATE

    /** What's still to be written: the 44.1 kHz copies (minus what's there), and the final stems. */
    private fun bytesNeeded(): Long {
        val part44 = frames44() * FRAME_BYTES
        val have = (workDir.listFiles() ?: emptyArray()).sumOf { it.length() }
        return (part44 * (1 + stems.size) - have).coerceAtLeast(0) + songFrames * FRAME_BYTES * stems.size + 50_000_000
    }

    private fun save(done: Int, total: Int) {
        val tmp = File(workDir, "job.tmp")
        tmp.writeText(
            JSONObject().put("stems", stems.joinToString(",") { it.name }).put("done", done).put("total", total).toString(),
        )
        rename(tmp, File(workDir, "job.json"))
    }

    private fun rename(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException("Couldn't save ${to.name}")
    }

    companion object {
        private const val FRAME_BYTES = 4

        /** ONNX Runtime is only packaged for 64-bit ARM. */
        val supported: Boolean
            get() = Process.is64Bit() && Build.SUPPORTED_64_BIT_ABIS.firstOrNull() == "arm64-v8a"

        /** The unfinished job in [workDir], if there is one. */
        fun load(workDir: File): Saved? = runCatching {
            val o = JSONObject(File(workDir, "job.json").readText())
            Saved(o.getString("stems").split(',').map(Stem::valueOf), o.getInt("done"), o.getInt("total"))
        }.getOrNull()

        private fun floats(n: Int): FloatBuffer =
            ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private fun pcm16(v: Float): Short = (v.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
    }
}
