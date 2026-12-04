package com.vathsa.tuner

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.SongLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Song practice: the library (import, delete) and the player (transport, A–B loop, transpose)
 * on the native engine. The engine runs only while the practice screen is showing ([enter] /
 * [leave]); the loaded song stays loaded across that.
 */
class PracticeViewModel(app: Application) : AndroidViewModel(app) {
    val library = SongLibrary.get(app)
    private val audioManager = app.getSystemService(AudioManager::class.java)

    data class Import(val progress: Float? = null, val error: String? = null)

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
    ) {
        val frames get() = song.frames
        val loopReady get() = loopA != null && loopB != null && loopB > loopA
    }

    private val _import = MutableStateFlow(Import())
    val import: StateFlow<Import> = _import.asStateFlow()

    private val _player = MutableStateFlow<Player?>(null)
    val player: StateFlow<Player?> = _player.asStateFlow()

    private var engineStarted = false
    private var poll: Job? = null
    private var importJob: Job? = null
    private var holdsFocus = false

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
        library.delete(song)
    }

    // --- Engine lifecycle ---

    /** The practice screen is showing and the mic is granted: run the engine. */
    fun enter() {
        if (engineStarted) return
        val preset = if (audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") {
            NativeEngine.InputPreset.Unprocessed
        } else {
            NativeEngine.InputPreset.VoiceRecognition
        }
        engineStarted = NativeEngine.start(preset, bufferBursts = 2) == null
        if (engineStarted) startPolling()
    }

    /** Leaving the screen or the app: pause and release the audio devices. */
    fun leave() {
        if (!engineStarted) return
        pause()
        poll?.cancel()
        NativeEngine.stop()
        engineStarted = false
    }

    // --- Player ---

    fun open(song: SongLibrary.Song) {
        if (_player.value?.song?.id == song.id) return
        pause()
        _player.value = Player(song, library.peaks(song))
        viewModelScope.launch {
            val frames = withContext(Dispatchers.IO) { NativeEngine.loadSong(library.pcmFile(song).path) }
            if (_player.value?.song?.id != song.id) return@launch
            NativeEngine.setLoop(0, 0, false)
            NativeEngine.setTranspose(0f)
            _player.update { it?.copy(loaded = frames != null) }
        }
    }

    /** Back to the library. The song is unloaded. */
    fun close() {
        pause()
        _player.value = null
        viewModelScope.launch(Dispatchers.IO) { NativeEngine.unloadSong() }
    }

    fun togglePlay() {
        val p = _player.value ?: return
        if (p.playing) pause() else play()
    }

    private fun play() {
        val p = _player.value ?: return
        if (!p.loaded || !engineStarted) return
        if (!holdsFocus) {
            if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
            holdsFocus = true
        }
        // At the end (and not looping), start again from the top.
        if (!p.loopOn && NativeEngine.playerState().readPos >= p.frames) NativeEngine.seek(0)
        NativeEngine.setPlaying(true)
        _player.update { it?.copy(playing = true) }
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

    /** Sets loop start (A) at what's being heard now. */
    fun setLoopA() = editLoop { p -> p.copy(loopA = p.position, loopB = p.loopB?.takeIf { it > p.position }) }

    /** Sets loop end (B) at what's being heard now, and turns the loop on. */
    fun setLoopB() = editLoop { p ->
        val a = p.loopA ?: 0L
        if (p.position <= a) p else p.copy(loopA = a, loopB = p.position, loopOn = true)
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

    private fun startPolling() {
        poll?.cancel()
        poll = viewModelScope.launch {
            while (isActive) {
                val p = _player.value
                if (p != null && p.loaded) {
                    val st = NativeEngine.playerState()
                    _player.update { it?.copy(position = st.heardPos, playing = st.playing) }
                    // Reached the end: let go of audio focus like a pause would.
                    if (p.playing && !st.playing) pause()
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
    }
}
