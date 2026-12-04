package com.vathsa.tuner

import android.app.Application
import android.util.Log
import com.vathsa.tuner.audio.WavWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vathsa.tuner.audio.MicSource
import com.vathsa.tuner.dsp.CustomTunings
import com.vathsa.tuner.dsp.Instrument
import com.vathsa.tuner.dsp.plausibleProvisional
import com.vathsa.tuner.settings.Settings
import com.vathsa.tuner.settings.SettingsStore
import kotlinx.coroutines.flow.map
import com.vathsa.tuner.dsp.NoteReading
import com.vathsa.tuner.dsp.TunerEngine
import com.vathsa.tuner.dsp.Tuning
import com.vathsa.tuner.dsp.Tunings
import com.vathsa.tuner.dsp.nearestNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** What the mic pipeline is doing right now. */
sealed interface ListenState {
    data object NoPermission : ListenState
    data class Listening(val update: TunerEngine.Update?) : ListenState
    data class Failed(val message: String) : ListenState
}

data class TunerUiState(
    val listen: ListenState = ListenState.NoPermission,
    /** null = chromatic mode. */
    val tuning: Tuning? = null,
    val reading: NoteReading? = null,
    /** A just-plucked note that isn't confirmed yet; show it tentatively (no cents). */
    val provisional: NoteReading? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class TunerViewModel(app: Application) : AndroidViewModel(app) {
    private val mic = MicSource(app)

    private val hasPermission = MutableStateFlow(false)

    /** Whether RECORD_AUDIO is granted, as last reported by the activity. */
    val permission: StateFlow<Boolean> = hasPermission.asStateFlow()

    private val store = SettingsStore.get(app)
    val settings: StateFlow<Settings> = store.settings

    /** Presets, then the user's own tunings. */
    val tunings: StateFlow<List<Tuning>> = settings
        .map { Tunings.all + it.customTunings }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Tunings.all + settings.value.customTunings)

    /** null = chromatic. Starts chromatic unless "remember last tuning" is on. */
    private val tuning = MutableStateFlow(
        settings.value.takeIf { it.rememberTuning }?.lastTuning?.let { name -> tunings.value.firstOrNull { it.name == name } },
    )

    fun onPermissionChanged(granted: Boolean) {
        hasPermission.value = granted
    }

    fun selectTuning(t: Tuning?) {
        tuning.value = t
        store.update { it.copy(lastTuning = t?.name) }
    }

    fun setA4(hz: Int) = store.update { it.copy(a4Hz = hz.coerceIn(CustomTunings.A4_MIN, CustomTunings.A4_MAX)) }

    fun setRememberTuning(on: Boolean) = store.update { it.copy(rememberTuning = on) }

    fun setKeepScreenOn(on: Boolean) = store.update { it.copy(keepScreenOn = on) }

    fun setPro(on: Boolean) = store.update { it.copy(pro = on) }

    fun setLastTool(tool: String) = store.update { it.copy(lastTool = tool) }

    /** Names a tuning can't use: every preset and custom tuning except [editing] itself. */
    fun takenNames(editing: Tuning?): List<String> = tunings.value.filter { it != editing }.map { it.name }

    /** Adds [updated], or replaces [original] with it. Keeps the selection pointing at it. */
    fun saveCustomTuning(original: Tuning?, updated: Tuning) {
        store.update { s ->
            val list = s.customTunings
            val i = list.indexOf(original)
            s.copy(
                customTunings = if (i >= 0) list.toMutableList().also { it[i] = updated } else list + updated,
                lastTuning = if (original != null && s.lastTuning == original.name) updated.name else s.lastTuning,
            )
        }
        if (original != null && tuning.value == original) tuning.value = updated
    }

    fun deleteCustomTuning(t: Tuning) {
        store.update { s ->
            s.copy(customTunings = s.customTunings - t, lastTuning = s.lastTuning.takeIf { it != t.name })
        }
        if (tuning.value == t) tuning.value = null
    }

    /** True while a debug clip is being captured. */
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    /**
     * Debug: tap to start capturing raw mic audio, tap again to stop and save it as a WAV
     * in app storage. Stops by itself after [MAX_CLIP_SECONDS].
     */
    fun toggleRecording() {
        _recording.value = !_recording.value
    }

    private val listen: Flow<ListenState> = hasPermission.flatMapLatest { granted ->
        if (granted) listenToMic() else flowOf(ListenState.NoPermission)
    }

    val state: StateFlow<TunerUiState> = combine(listen, tuning.asStateFlow(), settings) { l, t, s ->
        val a4 = s.a4Hz.toDouble()
        val update = (l as? ListenState.Listening)?.update
        fun read(hz: Double) = t?.nearestString(hz, a4) ?: nearestNote(hz, a4)
        val reading = update?.frequencyHz?.let(::read)
        val provisional = update?.provisionalHz?.takeIf { plausibleProvisional(it, t, a4) }?.let(::read)
        TunerUiState(l, t, reading, provisional)
    }.stateIn(
        viewModelScope,
        // UI stops collecting in the background → after 2 s the mic flow is cancelled and released.
        SharingStarted.WhileSubscribed(stopTimeoutMillis = 2_000),
        TunerUiState(),
    )

    private fun listenToMic(): Flow<ListenState> = flow<ListenState> {
        emit(ListenState.Listening(null))
        var engine: TunerEngine? = null
        var engineInstrument: Instrument? = null
        var n = 0
        var clip: FloatArray? = null
        var clipLen = 0
        // Chunks the size of one hop, so each reading reaches the UI as soon as it exists.
        mic.chunks(chunkSize = FRAME_SIZE / 8).collect { chunk ->
            // Chromatic mode uses the guitar range. Switching instrument starts a fresh engine,
            // so no smoothing history carries over from the old range.
            val instrument = tuning.value?.instrument ?: Instrument.Guitar
            val e = engine?.takeIf { it.sampleRate == chunk.sampleRate && engineInstrument == instrument }
                ?: TunerEngine(instrument.detector(chunk.sampleRate, FRAME_SIZE)).also {
                    engine = it
                    engineInstrument = instrument
                }

            if (_recording.value) {
                val buf = clip ?: FloatArray(chunk.sampleRate * MAX_CLIP_SECONDS).also { clip = it; clipLen = 0 }
                val take = minOf(chunk.count, buf.size - clipLen)
                chunk.samples.copyInto(buf, clipLen, 0, take)
                clipLen += take
                if (clipLen == buf.size) _recording.value = false // hit the cap
            }
            // Stopped (by tap or cap): save whatever was captured.
            val captured = clip
            if (!_recording.value && captured != null) {
                saveClip(captured, clipLen, chunk.sampleRate)
                clip = null
            }

            // One UI update per chunk is plenty; take the newest hop.
            e.process(chunk.samples, chunk.count).lastOrNull()?.let { u ->
                // ~2 lines/s, for calibrating on-device: `adb logcat -s Tuner`
                if (BuildConfig.DEBUG && n++ % 12 == 0) {
                    Log.i(
                        TAG,
                        "level=%.1f dB gate=%.1f dB hz=%s held=%s".format(
                            u.levelDb, u.gateDb, u.frequencyHz?.let { "%.2f".format(it) }, u.held,
                        ),
                    )
                }
                emit(ListenState.Listening(u))
            }
        }
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(ListenState.Failed(it.message ?: it.toString())) }

    /** Runs [DetectorBenchmark] off the main thread; results go to logcat. */
    fun runBenchmark() {
        viewModelScope.launch(Dispatchers.Default) { DetectorBenchmark.run() }
    }

    private suspend fun saveClip(samples: FloatArray, count: Int, sampleRate: Int) = withContext(Dispatchers.IO) {
        val name = "rec-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".wav"
        val file = File(File(getApplication<Application>().filesDir, "recordings"), name)
        WavWriter.write(file, samples, count, sampleRate)
        Log.i(TAG, "Saved clip: ${file.absolutePath}")
    }

    private companion object {
        const val TAG = "Tuner"
        const val FRAME_SIZE = 4096
        const val MAX_CLIP_SECONDS = 20
    }
}
