package com.vathsa.tuner

import android.app.Application
import android.content.Context
import androidx.core.content.edit
import android.util.Log
import com.vathsa.tuner.audio.WavWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.withContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vathsa.tuner.audio.MicSource
import com.vathsa.tuner.dsp.NoteReading
import com.vathsa.tuner.dsp.TunerEngine
import com.vathsa.tuner.dsp.Tuning
import com.vathsa.tuner.dsp.Tunings
import com.vathsa.tuner.dsp.Yin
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
    val tuning: Tuning? = Tunings.Standard,
    val reading: NoteReading? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class TunerViewModel(app: Application) : AndroidViewModel(app) {
    private val mic = MicSource(app)

    private val prefs = app.getSharedPreferences("tuner", Context.MODE_PRIVATE)

    private val hasPermission = MutableStateFlow(false)

    /** Last used tuning, remembered across launches. "" = chromatic. */
    private val tuning = MutableStateFlow<Tuning?>(
        when (val saved = prefs.getString(KEY_TUNING, null)) {
            null -> Tunings.Standard // first launch
            "" -> null // chromatic
            else -> Tunings.byName(saved) ?: Tunings.Standard // renamed/removed preset
        },
    )

    val tunings: List<Tuning> = Tunings.all

    fun onPermissionChanged(granted: Boolean) {
        hasPermission.value = granted
    }

    fun selectTuning(t: Tuning?) {
        tuning.value = t
        prefs.edit { putString(KEY_TUNING, t?.name ?: "") }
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

    val state: StateFlow<TunerUiState> = combine(listen, tuning.asStateFlow()) { l, t ->
        val hz = (l as? ListenState.Listening)?.update?.frequencyHz
        val reading = hz?.let { t?.nearestString(it) ?: nearestNote(it) }
        TunerUiState(l, t, reading)
    }.stateIn(
        viewModelScope,
        // UI stops collecting in the background → after 2 s the mic flow is cancelled and released.
        SharingStarted.WhileSubscribed(stopTimeoutMillis = 2_000),
        TunerUiState(),
    )

    private fun listenToMic(): Flow<ListenState> = flow<ListenState> {
        emit(ListenState.Listening(null))
        var engine: TunerEngine? = null
        var n = 0
        var clip: FloatArray? = null
        var clipLen = 0
        mic.chunks().collect { chunk ->
            val e = engine?.takeIf { it.sampleRate == chunk.sampleRate }
                ?: TunerEngine(Yin(chunk.sampleRate, FRAME_SIZE)).also { engine = it }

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

    private suspend fun saveClip(samples: FloatArray, count: Int, sampleRate: Int) = withContext(Dispatchers.IO) {
        val name = "rec-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".wav"
        val file = File(File(getApplication<Application>().filesDir, "recordings"), name)
        WavWriter.write(file, samples, count, sampleRate)
        Log.i(TAG, "Saved clip: ${file.absolutePath}")
    }

    private companion object {
        const val TAG = "Tuner"
        const val KEY_TUNING = "tuning"
        const val FRAME_SIZE = 4096
        const val MAX_CLIP_SECONDS = 20
    }
}
