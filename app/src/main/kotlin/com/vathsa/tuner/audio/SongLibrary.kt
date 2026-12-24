package com.vathsa.tuner.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.vathsa.tuner.dsp.Resampler
import com.vathsa.tuner.dsp.Stem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The user's imported songs, in app storage (filesDir/songs/<id>/):
 *  - `original.<ext>`: the file as imported, kept for re-decoding.
 *  - `audio.pcm`: decoded 16-bit stereo little-endian PCM at [NativeEngine.SAMPLE_RATE], no
 *    header; what the engine plays. ~11 MB per minute.
 *  - `peaks.f32`: max |sample| per [PEAK_FRAMES] frames, for drawing the waveform.
 *  - `meta.json`: title, artist, length.
 *  - `take.pcm` + `take.json`: the user's latest recording (16-bit mono PCM at the engine rate)
 *    and where it sits in the song.
 *  - `stem_<name>.pcm`: a part separated out of the song, same format and length as `audio.pcm`.
 *  - `stems.part/`: an unfinished separation (see StemSeparator).
 */
class SongLibrary private constructor(private val context: Context) {
    data class Song(
        val id: String,
        val title: String,
        val artist: String?,
        val frames: Long,
        val addedAt: Long,
    ) {
        val seconds get() = frames.toDouble() / NativeEngine.SAMPLE_RATE
    }

    /**
     * A recording. Take frame k lines up with song frame [start] + k ([start] can be negative:
     * the first [latencyFrames] of input were captured before the song frame recording began
     * at was heard). [calibrated] says whether [latencyFrames] was measured or only estimated.
     */
    data class Take(
        val start: Long,
        val frames: Long,
        val latencyFrames: Int,
        val calibrated: Boolean,
        val recordedAt: Long,
    )

    private val root = File(context.filesDir, "songs").apply { mkdirs() }

    private val _songs = MutableStateFlow(loadAll())
    /** Newest first. */
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    fun pcmFile(song: Song) = File(dir(song.id), "audio.pcm")

    fun peaks(song: Song): FloatArray {
        val bytes = File(dir(song.id), "peaks.f32").takeIf { it.exists() }?.readBytes() ?: return FloatArray(0)
        val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    fun takeFile(song: Song) = File(dir(song.id), "take.pcm")

    /** Where a recording in progress is written; renamed to [takeFile] when it's kept. */
    fun takeTempFile(song: Song) = File(dir(song.id), "take.recording.pcm")

    fun take(song: Song): Take? = runCatching {
        val o = JSONObject(File(dir(song.id), "take.json").readText())
        Take(o.getLong("start"), o.getLong("frames"), o.getInt("latency"), o.getBoolean("calibrated"), o.getLong("at"))
    }.getOrNull()?.takeIf { takeFile(song).exists() }

    /** Keeps the just-recorded temp file as the song's take. */
    fun saveTake(song: Song, take: Take) {
        val tmp = takeTempFile(song)
        check(tmp.renameTo(takeFile(song))) { "Couldn't save the recording" }
        File(dir(song.id), "take.json").writeText(
            JSONObject()
                .put("start", take.start)
                .put("frames", take.frames)
                .put("latency", take.latencyFrames)
                .put("calibrated", take.calibrated)
                .put("at", take.recordedAt)
                .toString(),
        )
    }

    fun deleteTake(song: Song) {
        File(dir(song.id), "take.json").delete()
        takeFile(song).delete()
        takeTempFile(song).delete()
    }

    fun stemFile(song: Song, stem: Stem) = File(dir(song.id), "stem_${stem.name.lowercase()}.pcm")

    fun stemWorkDir(song: Song) = File(dir(song.id), "stems.part")

    /** The stems separated so far. */
    fun stems(song: Song): List<Stem> = Stem.entries.filter { stemFile(song, it).exists() }

    fun deleteStems(song: Song, stems: Set<Stem>) {
        for (s in stems) stemFile(song, s).delete()
    }

    fun delete(song: Song) {
        dir(song.id).deleteRecursively()
        _songs.value = _songs.value.filter { it.id != song.id }
    }

    /**
     * Copies [uri] in, decodes and resamples it. [onProgress] gets 0..1. On failure or
     * cancellation nothing is left behind.
     */
    suspend fun import(uri: Uri, onProgress: (Float) -> Unit): Song = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val dir = dir(id).apply { mkdirs() }
        try {
            val name = displayName(uri)
            val ext = name?.substringAfterLast('.', "")?.takeIf { it.length in 1..5 } ?: "audio"
            val original = File(dir, "original.$ext")
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Couldn't open the file" }
                original.outputStream().use { input.copyTo(it) }
            }
            val (title, artist) = tags(original, fallback = name?.substringBeforeLast('.') ?: "Untitled")
            val frames = decode(original, File(dir, "audio.pcm"), File(dir, "peaks.f32"), onProgress)
            val song = Song(id, title, artist, frames, System.currentTimeMillis())
            File(dir, "meta.json").writeText(
                JSONObject()
                    .put("title", song.title)
                    .put("artist", song.artist ?: JSONObject.NULL)
                    .put("frames", song.frames)
                    .put("addedAt", song.addedAt)
                    .toString(),
            )
            _songs.value = listOf(song) + _songs.value
            song
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    private fun dir(id: String) = File(root, id)

    private fun loadAll(): List<Song> =
        (root.listFiles() ?: emptyArray()).mapNotNull { d ->
            runCatching {
                val o = JSONObject(File(d, "meta.json").readText())
                Song(
                    id = d.name,
                    title = o.getString("title"),
                    artist = o.optString("artist").takeIf { !o.isNull("artist") && it.isNotEmpty() },
                    frames = o.getLong("frames"),
                    addedAt = o.getLong("addedAt"),
                )
            }.getOrNull()
        }.sortedByDescending { it.addedAt }

    private fun displayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun tags(file: File, fallback: String): Pair<String, String?> {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            val title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            val artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }
            (title ?: fallback) to artist
        } catch (_: Exception) {
            fallback to null
        } finally {
            r.release()
        }
    }

    /**
     * Decodes the first audio track of [input] with MediaCodec, converts it to stereo,
     * resamples to the engine rate, and writes 16-bit PCM to [pcmOut] and peaks to [peaksOut].
     * Returns the number of frames written.
     */
    private suspend fun decode(input: File, pcmOut: File, peaksOut: File, onProgress: (Float) -> Unit): Long {
        val extractor = MediaExtractor()
        extractor.setDataSource(input.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: run {
            extractor.release()
            error("No audio in this file")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        // Ask for float output; decoders that ignore it give 16-bit, which is handled below.
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()

        val writer = PcmWriter(pcmOut)
        var resampler: Resampler? = null
        var outRate = 0
        var outChannels = 0
        var floatPcm = false
        var stereo = FloatArray(0)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var lastProgress = -1
        try {
            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = extractor.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        outRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        outChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                        resampler = Resampler(outRate, NativeEngine.SAMPLE_RATE, 2)
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        if (info.size > 0) {
                            if (resampler == null) {
                                // Some decoders skip FORMAT_CHANGED: fall back to the track's format.
                                outRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                                outChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                floatPcm = false
                                resampler = Resampler(outRate, NativeEngine.SAMPLE_RATE, 2)
                            }
                            val frames = info.size / ((if (floatPcm) 4 else 2) * outChannels)
                            if (stereo.size < frames * 2) stereo = FloatArray(frames * 2)
                            toStereo(buf, frames, outChannels, floatPcm, stereo)
                            resampler.process(stereo, frames, writer::write)
                        }
                        val endOfStream = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (durationUs > 0) {
                            val pct = (100.0 * info.presentationTimeUs / durationUs).roundToInt().coerceIn(0, 100)
                            if (pct != lastProgress) {
                                lastProgress = pct
                                onProgress(pct / 100f)
                            }
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (endOfStream) break
                    }
                }
            }
            resampler?.flush(writer::write)
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
            writer.close()
        }
        if (writer.frames == 0L) error("Couldn't decode any audio")
        writer.writePeaks(peaksOut)
        return writer.frames
    }

    /** Interleaved PCM (any channel count) → interleaved stereo floats. Mono is duplicated. */
    private fun toStereo(buf: ByteBuffer, frames: Int, channels: Int, float: Boolean, out: FloatArray) {
        for (f in 0 until frames) {
            val base = f * channels
            fun sample(c: Int): Float =
                if (float) buf.getFloat(buf.position() + (base + c) * 4)
                else buf.getShort(buf.position() + (base + c) * 2) / 32768f
            val l = sample(0)
            val r = if (channels > 1) sample(1) else l
            out[2 * f] = l
            out[2 * f + 1] = r
        }
    }

    /** Writes stereo floats as 16-bit LE PCM and gathers waveform peaks. */
    private class PcmWriter(file: File) {
        private val out = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
        private val bytes = ByteBuffer.allocate(8192 * 4).order(ByteOrder.LITTLE_ENDIAN)
        private val peaks = ArrayList<Float>()
        private var bucketPeak = 0f
        private var bucketFrames = 0
        var frames = 0L
            private set

        fun write(buf: FloatArray, n: Int) {
            var f = 0
            while (f < n) {
                bytes.clear()
                val chunk = minOf(n - f, bytes.capacity() / 4)
                for (i in 0 until chunk) {
                    val l = buf[2 * (f + i)].coerceIn(-1f, 1f)
                    val r = buf[2 * (f + i) + 1].coerceIn(-1f, 1f)
                    bytes.putShort((l * 32767f).roundToInt().toShort())
                    bytes.putShort((r * 32767f).roundToInt().toShort())
                    bucketPeak = max(bucketPeak, max(abs(l), abs(r)))
                    if (++bucketFrames == PEAK_FRAMES) {
                        peaks += bucketPeak
                        bucketPeak = 0f
                        bucketFrames = 0
                    }
                }
                out.write(bytes.array(), 0, chunk * 4)
                f += chunk
            }
            frames += n
        }

        fun close() = out.close()

        fun writePeaks(file: File) {
            if (bucketFrames > 0) peaks += bucketPeak
            val b = ByteBuffer.allocate(peaks.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (p in peaks) b.putFloat(p)
            file.writeBytes(b.array())
        }
    }

    companion object {
        /** Frames per waveform peak: ~21 ms, fine enough to zoom in later. */
        const val PEAK_FRAMES = 1024

        @Volatile private var instance: SongLibrary? = null

        fun get(context: Context): SongLibrary =
            instance ?: synchronized(this) {
                instance ?: SongLibrary(context.applicationContext).also { instance = it }
            }
    }
}
