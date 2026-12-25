package com.vathsa.tuner

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vathsa.tuner.audio.AudioRoutes
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.SongLibrary
import com.vathsa.tuner.audio.StemSeparator
import com.vathsa.tuner.dsp.LatencyCalibration
import com.vathsa.tuner.dsp.Stem
import com.vathsa.tuner.settings.LatencyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Song practice: the library (import, delete) and the player (transport, A–B loop, transpose,
 * recording a take lined up with the song, hearing yourself, separated stems) on the native engine. The engine
 * runs only while the practice screen is showing ([enter] / [leave]); the loaded song stays
 * loaded across that.
 */
class PracticeViewModel(app: Application) : AndroidViewModel(app) {
    val library = SongLibrary.get(app)
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val latencies = LatencyStore.get(app)

    data class Import(val progress: Float? = null, val error: String? = null)

    /** The round trip used to line takes up: measured on this route, or Android's estimate. */
    data class Timing(val frames: Int, val calibrated: Boolean, val route: String) {
        val ms get() = frames * 1000.0 / NativeEngine.SAMPLE_RATE
    }

    /** One part of the song in the mix. */
    data class Part(val on: Boolean = true, val db: Float = 0f)

    data class Player(
        val song: SongLibrary.Song,
        val peaks: FloatArray,
        val loaded: Boolean = false,
        val playing: Boolean = false,
        /** What's being heard now, in frames. */
        val position: Long = 0,
        val loopA: Long? = null,
        val loopB: Long? = null,
        val loopOn: Boolean = false,
        val transpose: Int = 0,
        val recording: Boolean = false,
        /** Frames recorded so far in the take being recorded. */
        val recorded: Long = 0,
        val take: SongLibrary.Take? = null,
        val hearTake: Boolean = true,
        val takeDb: Float = 0f,
        val songDb: Float = 0f,
        /** The separated stems that are loaded. */
        val stems: Map<Stem, Part> = emptyMap(),
        /** The song minus its [stems]. */
        val rest: Part = Part(),
        /** A separation that was stopped part-way. */
        val unfinished: StemSeparator.Saved? = null,
        val monitor: Boolean = false,
        val monitorDb: Float = 0f,
        val output: AudioRoutes.Device? = null,
        val timing: Timing? = null,
        val measuring: Boolean = false,
        /** One-off note for the user (why a take ended, a failed measurement). */
        val message: String? = null,
    ) {
        val frames get() = song.frames
        val loopReady get() = loopA != null && loopB != null && loopB > loopA
        val monitorBlocked get() = AudioRoutes.isSpeaker(output)
    }

    /** Engine settings to experiment with, and what they give. Shown in debug builds. */
    data class Diagnostics(
        val preset: NativeEngine.InputPreset,
        val bufferBursts: Int = DEFAULT_BURSTS,
        val info: NativeEngine.Info? = null,
        /** Measured round trips on the current route and settings, oldest first. */
        val history: List<LatencyStore.Entry> = emptyList(),
        val lastMeasurement: LatencyCalibration.Result? = null,
    )

    private val _import = MutableStateFlow(Import())
    val import: StateFlow<Import> = _import.asStateFlow()

    private val _player = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> = _player.asStateFlow()

    private val _inputDb = MutableStateFlow(MIN_DB)

    /** Mic peak in dBFS, with a slow fall so a meter is readable. Apart from [player]: it changes 30 times a second. */
    val inputDb: StateFlow<Float> = _inputDb.asStateFlow()

    private val _diagnostics = MutableStateFlow(Diagnostics(defaultPreset()))
    val diagnostics: StateFlow<Diagnostics> = _diagnostics.asStateFlow()

    private var engineStarted = false

    /** The engine has the mic, not just the output. */
    private var micOn = false
    private var engineError: String? = null
    private var poll: Job? = null
    private var importJob: Job? = null
    private var recJob: Job? = null
    private var holdsFocus = false

    /** Loading into the engine, one at a time, so a late load can't land on the next song. */
    private val loading = Mutex()

    init {
        // A separation started, finished or stopped.
        viewModelScope.launch {
            var was: String? = null
            StemService.state.collect { s ->
                if (s?.songId != was) {
                    was = s?.songId
                    if (s == null) _player.value?.song?.let { loadStems(it) }
                }
            }
        }
    }

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                viewModelScope.launch { pause() }
            }
        }
        .build()

    // --- Library ---

    fun importSong(uri: Uri) {
        if (importJob?.isActive == true) return
        importJob = viewModelScope.launch {
            _import.value = Import(progress = 0f)
            try {
                library.import(uri) { p -> _import.update { it.copy(progress = p) } }
                _import.value = Import()
            } catch (e: CancellationException) {
                _import.value = Import()
                throw e
            } catch (e: Exception) {
                _import.value = Import(error = e.message ?: "Couldn't import that file")
            }
        }
    }

    fun cancelImport() {
        importJob?.cancel()
    }

    fun dismissImportError() {
        _import.value = Import()
    }

    fun delete(song: SongLibrary.Song) {
        if (_player.value?.song?.id == song.id) close()
        viewModelScope.launch {
            if (StemService.state.value?.songId == song.id) {
                stopSeparating()
                StemService.state.first { it?.songId != song.id }
            }
            withContext(Dispatchers.IO) { library.delete(song) }
        }
    }

    // --- Engine lifecycle ---

    /** The practice screen is showing: run the engine, with the [mic] if it's allowed. */
    fun enter(mic: Boolean) {
        if (engineStarted && micOn == mic) return
        leave()
        micOn = mic
        val err = NativeEngine.start(_diagnostics.value.preset, _diagnostics.value.bufferBursts, mic)
        engineStarted = err == null
        engineError = err?.let { "Couldn't start audio (Oboe error $it)" }
        if (engineStarted) {
            applyMix()
            startPolling()
        }
    }

    /** Leaving the screen or the app: pause and release the audio devices. */
    fun leave() {
        if (!engineStarted) return
        pause()
        NativeEngine.setMonitor(false, 0f)
        poll?.cancel()
        NativeEngine.stop()
        engineStarted = false
        _inputDb.value = MIN_DB
    }

    private fun defaultPreset() =
        if (audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") {
            NativeEngine.InputPreset.Unprocessed
        } else {
            NativeEngine.InputPreset.VoiceRecognition
        }

    fun setPreset(preset: NativeEngine.InputPreset) = reconfigure { it.copy(preset = preset) }

    fun setBufferBursts(n: Int) = reconfigure { it.copy(bufferBursts = n.coerceIn(1, MAX_BURSTS)) }

    /** Changes the engine's settings, which takes a restart (and pauses the song). */
    private fun reconfigure(transform: (Diagnostics) -> Diagnostics) {
        val p = _player.value
        if (p?.measuring == true || recJob?.isActive == true) return
        _diagnostics.update { transform(it).copy(lastMeasurement = null) }
        if (engineStarted) {
            leave()
            enter(micOn)
            engineError?.let { e -> _player.update { it?.copy(message = e) } }
        }
    }

    // --- Player ---

    fun open(song: SongLibrary.Song) {
        if (_player.value?.song?.id == song.id) return
        pause()
        _player.value = Player(song, library.peaks(song), take = library.take(song))
        viewModelScope.launch {
            val frames = loading.withLock {
                if (_player.value?.song?.id != song.id) return@launch
                withContext(Dispatchers.IO) {
                    NativeEngine.loadStems(emptyList())
                    val f = NativeEngine.loadSong(library.pcmFile(song).path)
                    val take = library.take(song)
                    if (take != null) NativeEngine.loadTake(library.takeFile(song).path, take.start) else NativeEngine.unloadTake()
                    f
                }
            }
            if (_player.value?.song?.id != song.id) return@launch
            loadStems(song)
            NativeEngine.setLoop(0, 0, false)
            NativeEngine.setTranspose(0f)
            _player.update { it?.copy(loaded = frames != null) }
            applyMix()
        }
    }

    /** Back to the library. The song is unloaded. */
    fun close() {
        stopRecording()
        pause()
        NativeEngine.setMonitor(false, 0f)
        _player.value = null
        viewModelScope.launch {
            loading.withLock {
                if (_player.value != null) return@launch // another song was opened meanwhile
                withContext(Dispatchers.IO) {
                    NativeEngine.unloadTake()
                    NativeEngine.loadStems(emptyList())
                    NativeEngine.unloadSong()
                }
            }
        }
    }

    // --- Stems ---

    /** Loads whatever stems [song] has now, keeping the mix of those already loaded. */
    private suspend fun loadStems(song: SongLibrary.Song) {
        loading.withLock {
            if (_player.value?.song?.id != song.id) return
            val (stems, unfinished) = withContext(Dispatchers.IO) {
                val found = library.stems(song)
                val ok = NativeEngine.loadStems(found.map { library.stemFile(song, it).path })
                (if (ok) found else emptyList()) to StemSeparator.load(library.stemWorkDir(song))
            }
            _player.update { p ->
                if (p?.song?.id != song.id) return@update p
                p.copy(stems = stems.associateWith { p.stems[it] ?: Part() }, unfinished = unfinished)
            }
        }
        applyMix()
    }

    fun separate(stems: Set<Stem>) {
        val p = _player.value ?: return
        if (p.recording) return
        StemService.start(getApplication(), p.song, stems.sorted())
    }

    fun stopSeparating() = StemService.stop(getApplication())

    fun discardUnfinished() = editStems { library.stemWorkDir(it).deleteRecursively() }

    /** Their sound goes back into the rest of the song. */
    fun deleteStems(stems: Set<Stem>) = editStems { library.deleteStems(it, stems) }

    private fun editStems(edit: (SongLibrary.Song) -> Unit) {
        val song = _player.value?.song ?: return
        if (StemService.state.value?.songId == song.id) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { edit(song) }
            loadStems(song)
        }
    }

    /** Changes a stem's part in the mix; null is everything else. */
    fun setPart(stem: Stem?, part: Part) {
        _player.update { p -> if (stem == null) p?.copy(rest = part) else p?.copy(stems = p.stems + (stem to part)) }
        applyMix()
    }

    fun togglePlay() {
        val p = _player.value ?: return
        if (p.playing) pause() else play()
    }

    private fun play(): Boolean {
        val p = _player.value ?: return false
        if (!p.loaded) return false
        if (!engineStarted) {
            _player.update { it?.copy(message = engineError ?: "Audio isn't running") }
            return false
        }
        if (!holdsFocus) {
            if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            holdsFocus = true
        }
        // At the end (and not looping), start again from the top.
        if (!p.loopOn && NativeEngine.playerState().readPos >= p.frames) NativeEngine.seek(0)
        NativeEngine.setPlaying(true)
        _player.update { it?.copy(playing = true) }
        return true
    }

    fun pause() {
        NativeEngine.setPlaying(false)
        _player.update { it?.copy(playing = false) }
        if (holdsFocus) {
            audioManager.abandonAudioFocusRequest(focusRequest)
            holdsFocus = false
        }
    }

    fun seek(frame: Long) {
        val p = _player.value ?: return
        val f = frame.coerceIn(0, p.frames)
        NativeEngine.seek(f)
        _player.update { it?.copy(position = f) }
    }

    fun skip(seconds: Int) {
        val p = _player.value ?: return
        seek(p.position + seconds.toLong() * NativeEngine.SAMPLE_RATE)
    }

    /** Loops [a, b), and turns the loop on. */
    fun setLoop(a: Long, b: Long) = editLoop { p ->
        if (p.recording || a < 0 || b > p.frames || b <= a) p else p.copy(loopA = a, loopB = b, loopOn = true)
    }

    fun toggleLoop() = editLoop { p -> if (p.loopReady) p.copy(loopOn = !p.loopOn) else p }

    fun clearLoop() = editLoop { p -> p.copy(loopA = null, loopB = null, loopOn = false) }

    private fun editLoop(transform: (Player) -> Player) {
        val next = _player.value?.let(transform) ?: return
        _player.value = next
        NativeEngine.setLoop(next.loopA ?: 0, next.loopB ?: 0, next.loopOn && next.loopReady)
        // Jump into the loop when it's switched on, rather than waiting to reach it.
        if (next.loopOn && next.loopReady && (next.position < next.loopA!! || next.position >= next.loopB!!)) {
            seek(next.loopA)
        }
    }

    fun setTranspose(semitones: Int) {
        val st = semitones.coerceIn(-MAX_TRANSPOSE, MAX_TRANSPOSE)
        NativeEngine.setTranspose(st.toFloat())
        _player.update { it?.copy(transpose = st) }
    }

    // --- Mix and monitoring ---

    fun setSongDb(db: Float) {
        _player.update { it?.copy(songDb = db) }
        applyMix()
    }

    fun setTakeDb(db: Float) {
        _player.update { it?.copy(takeDb = db) }
        applyMix()
    }

    fun setHearTake(on: Boolean) {
        _player.update { it?.copy(hearTake = on) }
        applyMix()
    }

    fun setMonitor(on: Boolean) {
        _player.update {
            it?.copy(
                monitor = on && !it.monitorBlocked,
                message = if (on && it.monitorBlocked) {
                    "Plug in wired or USB headphones to hear yourself: through the speaker it would feed back."
                } else {
                    it.message
                },
            )
        }
        applyMix()
    }

    fun setMonitorDb(db: Float) {
        _player.update { it?.copy(monitorDb = db) }
        applyMix()
    }

    private fun applyMix() {
        val p = _player.value
        fun gain(db: Float) = 10f.pow(db / 20f)
        fun gain(part: Part) = if (part.on) gain(part.db) else 0f
        // Once there are stems, their faders replace the song's.
        NativeEngine.setSongGain(if (p == null || p.stems.isNotEmpty()) 1f else if (p.rest.on) gain(p.songDb) else 0f)
        NativeEngine.setStemMix(gain(p?.rest ?: Part()), p?.stems.orEmpty().values.map(::gain).toFloatArray())
        NativeEngine.setTakeGain(if (p?.hearTake != false) gain(p?.takeDb ?: 0f) else 0f)
        NativeEngine.setMonitor(p?.monitor == true, gain(p?.monitorDb ?: 0f))
    }

    fun dismissMessage() = _player.update { it?.copy(message = null) }

    // --- Timing ---

    /** Measures the round trip on the current route (chirps through the output) and saves it. */
    fun measureLatency() {
        val p = _player.value ?: return
        if (!engineStarted || !micOn || p.measuring || p.recording) return
        pause()
        viewModelScope.launch {
            _player.update { it?.copy(measuring = true, message = null) }
            val info = NativeEngine.info()
            val result = AudioRoutes.measure(info.sampleRate)
            val key = AudioRoutes.key(audioManager, info, _diagnostics.value.bufferBursts)
            _diagnostics.update { it.copy(lastMeasurement = result) }
            val message = when {
                result is LatencyCalibration.Result.Measured && key != null -> {
                    latencies.add(key, LatencyStore.Entry(result.lagFrames, result.sampleRate, System.currentTimeMillis()))
                    null
                }
                result is LatencyCalibration.Result.Measured -> "Couldn't tell which devices are in use; not saved"
                result is LatencyCalibration.Result.NotHeard -> "Didn't hear the test sound. Turn the volume up and try again"
                result is LatencyCalibration.Result.Inconsistent -> "The test sounds disagreed (echo or noise?). Try again somewhere quieter"
                else -> "The measurement didn't finish"
            }
            _player.update { it?.copy(measuring = false, message = message, timing = timing()) }
        }
    }

    /** The latency to line takes up with, for the route the engine is on now. */
    private fun timing(): Timing? {
        if (!micOn) return null
        val info = NativeEngine.info().takeIf { it.sampleRate > 0 } ?: return null
        val out = AudioRoutes.device(audioManager, info.outDeviceId, output = true)
        val inp = AudioRoutes.device(audioManager, info.inDeviceId, output = false)
        val name = "${out?.name ?: "?"} → ${inp?.name ?: "?"}"
        AudioRoutes.key(out, inp, info, _diagnostics.value.bufferBursts)?.let(latencies::latest)?.let {
            return Timing(it.frames, calibrated = true, route = name)
        }
        // Not measured here: Android's own estimate (on the speaker it was ~15 ms short).
        val ms = (info.outLatencyMs ?: return null) + (info.inLatencyMs ?: 0.0)
        return Timing((ms * info.sampleRate / 1000).roundToInt(), calibrated = false, route = name)
    }

    // --- Recording ---

    fun toggleRecord() {
        if (_player.value?.recording == true) stopRecording() else startRecording()
    }

    /**
     * Records from now (starting playback if needed) until stopped, or until the song pauses,
     * ends, seeks or loops. The take is shifted by the round-trip latency so it lines up with
     * the song, and replaces the previous take.
     */
    private fun startRecording() {
        val p = _player.value ?: return
        if (!p.loaded || !engineStarted || !micOn || recJob?.isActive == true || p.measuring) return
        val timing = timing() ?: run {
            _player.update { it?.copy(message = "Audio isn't running") }
            return
        }
        val song = p.song
        NativeEngine.setRecordArmed(true)
        if (!p.playing && !play()) {
            NativeEngine.setRecordArmed(false)
            return
        }
        _player.update { it?.copy(recording = true, recorded = 0, timing = timing, message = null) }
        recJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { writeTake(song, timing) }
            _player.update { cur ->
                if (cur?.song?.id != song.id) return@update cur
                cur.copy(
                    recording = false,
                    take = result.take ?: cur.take,
                    message = result.message,
                )
            }
        }
    }

    fun stopRecording() {
        NativeEngine.setRecordArmed(false)
    }

    fun deleteTake() {
        val p = _player.value ?: return
        if (p.recording) return
        library.deleteTake(p.song)
        _player.update { it?.copy(take = null) }
        viewModelScope.launch(Dispatchers.IO) { NativeEngine.unloadTake() }
    }

    private class TakeResult(val take: SongLibrary.Take?, val message: String?)

    /** Drains the engine's recording into the temp file until the take ends, then keeps it. */
    private suspend fun writeTake(song: SongLibrary.Song, timing: Timing): TakeResult {
        val tmp = library.takeTempFile(song)
        val buf = FloatArray(8192)
        val bytes = ByteBuffer.allocate(buf.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0L
        var started = false
        var st: NativeEngine.RecState
        BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { out ->
            fun drain() {
                while (true) {
                    val n = NativeEngine.readRecorded(buf)
                    if (n <= 0) return
                    bytes.clear()
                    for (i in 0 until n) bytes.putShort((buf[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort())
                    out.write(bytes.array(), 0, n * 2)
                    frames += n
                }
            }
            while (true) {
                st = NativeEngine.recState()
                if (st.active) started = true
                drain()
                if (started) _player.update { it?.copy(recorded = frames) }
                // Done once disarmed and inactive (by the user, or by the engine ending it).
                if (!st.armed && !st.active) break
                delay(20)
            }
            drain()
        }
        val why = when (st.end) {
            NativeEngine.RecEnd.Jump -> "Recording stopped at the jump (loop or seek)."
            NativeEngine.RecEnd.Overflow -> "Recording stopped: the phone fell behind writing it."
            NativeEngine.RecEnd.Stopped, NativeEngine.RecEnd.None -> null
        }
        if (!started || frames < NativeEngine.SAMPLE_RATE / 2) {
            tmp.delete()
            return TakeResult(null, why ?: if (started) "Too short to keep." else null)
        }
        val take = SongLibrary.Take(
            start = st.startSong - timing.frames,
            frames = frames,
            latencyFrames = timing.frames,
            calibrated = timing.calibrated,
            recordedAt = System.currentTimeMillis(),
        )
        return try {
            library.saveTake(song, take)
            NativeEngine.loadTake(library.takeFile(song).path, take.start)
            TakeResult(take, why)
        } catch (e: Exception) {
            tmp.delete()
            TakeResult(null, e.message ?: "Couldn't save the recording")
        }
    }

    private fun startPolling() {
        poll?.cancel()
        poll = viewModelScope.launch {
            var tick = 0
            while (isActive) {
                val peak = NativeEngine.takeInputPeak()
                val db = if (peak > 0f) 20 * log10(peak) else MIN_DB
                // Instant rise, ~20 dB/s fall.
                _inputDb.update { max(db, it - 20f * POLL_MS / 1000f).coerceIn(MIN_DB, 0f) }
                val p = _player.value
                if (p != null && p.loaded) {
                    val st = NativeEngine.playerState()
                    _player.update { it?.copy(position = st.heardPos, playing = st.playing) }
                    // Reached the end: let go of audio focus like a pause would.
                    if (p.playing && !st.playing) pause()
                }
                // Devices change rarely (plugging in headphones): check twice a second.
                if (p != null && tick++ % 15 == 0) {
                    val info = NativeEngine.info()
                    val out = AudioRoutes.device(audioManager, info.outDeviceId, output = true)
                    _player.update { it?.copy(output = out, timing = if (it.recording) it.timing else timing()) }
                    if (BuildConfig.DEBUG) {
                        _diagnostics.update { d ->
                            val key = AudioRoutes.key(audioManager, info, d.bufferBursts)
                            d.copy(info = info, history = key?.let(latencies::history).orEmpty())
                        }
                    }
                    if (AudioRoutes.isSpeaker(out) && _player.value?.monitor == true) setMonitor(false)
                }
                delay(POLL_MS)
            }
        }
    }

    override fun onCleared() {
        leave()
    }

    companion object {
        const val MAX_TRANSPOSE = 12
        const val POLL_MS = 33L

        /** Output buffer: 2 bursts leaves headroom for the pitch shifter. */
        const val DEFAULT_BURSTS = 2
        const val MAX_BURSTS = 8

        /** Bottom of the input meter. */
        const val MIN_DB = -60f
    }
}
