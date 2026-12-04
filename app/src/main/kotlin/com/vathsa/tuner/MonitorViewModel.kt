package com.vathsa.tuner

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vathsa.tuner.audio.AudioRoutes
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.dsp.LatencyCalibration
import com.vathsa.tuner.settings.LatencyStore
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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Drives the native engine for the Monitor screen: start/stop, live monitoring with gain, and
 * round-trip latency calibration. Also a test bench for the engine: stream diagnostics, input
 * preset and output buffer size can be changed to see their effect on latency and glitches.
 */
class MonitorViewModel(app: Application) : AndroidViewModel(app) {
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val latencies = LatencyStore.get(app)

    sealed interface Calibration {
        data object Idle : Calibration
        data object Running : Calibration
        data class Done(val result: LatencyCalibration.Result, val route: String) : Calibration
        data class Failed(val message: String) : Calibration
    }

    data class State(
        val running: Boolean = false,
        val error: String? = null,
        val preset: NativeEngine.InputPreset,
        val bufferBursts: Int = 2,
        val monitor: Boolean = false,
        val gainDb: Float = 0f,
        val info: NativeEngine.Info? = null,
        val outRoute: AudioRoutes.Device? = null,
        val inRoute: AudioRoutes.Device? = null,
        /** Input peak in dBFS, with a slow fall so the meter is readable. */
        val levelDb: Float = MIN_DB,
        val calibration: Calibration = Calibration.Idle,
        /** Earlier measurements on the current route and settings, oldest first. */
        val saved: List<LatencyStore.Entry> = emptyList(),
    ) {
        /** Monitoring through the phone's own speaker just feeds back into the mic. */
        val monitorBlocked get() = AudioRoutes.isSpeaker(outRoute)
    }

    private val _state = MutableStateFlow(State(preset = defaultPreset()))
    val state: StateFlow<State> = _state.asStateFlow()

    private var poll: Job? = null

    /** Whether this screen started the engine: other screens (practice) run it too. */
    private var started = false
    private var calJob: Job? = null

    private fun defaultPreset() =
        if (audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") {
            NativeEngine.InputPreset.Unprocessed
        } else {
            NativeEngine.InputPreset.VoiceRecognition
        }

    fun start() {
        val s = _state.value
        val err = NativeEngine.start(s.preset, s.bufferBursts)
        if (err != null) {
            _state.update { it.copy(running = false, error = "Couldn't start audio (Oboe error $err)") }
            return
        }
        started = true
        _state.update { it.copy(running = true, error = null) }
        applyMonitor()
        poll?.cancel()
        poll = viewModelScope.launch {
            var level = MIN_DB
            while (isActive) {
                val info = NativeEngine.info()
                val peak = NativeEngine.takeInputPeak()
                val db = if (peak > 0f) (20 * log10(peak)).coerceAtLeast(MIN_DB) else MIN_DB
                // Instant rise, ~20 dB/s fall.
                level = max(db, level - 20f * POLL_MS / 1000f)
                _state.update {
                    val next = it.copy(
                        running = NativeEngine.running,
                        info = info,
                        outRoute = AudioRoutes.device(audioManager, info.outDeviceId, output = true),
                        inRoute = AudioRoutes.device(audioManager, info.inDeviceId, output = false),
                        levelDb = level,
                    )
                    next.copy(saved = savedFor(storeRoute(next)))
                }
                // A route change (e.g. headphones unplugged) may land on the speaker.
                if (_state.value.monitorBlocked && _state.value.monitor) setMonitor(false)
                delay(POLL_MS)
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        poll?.cancel()
        calJob?.cancel()
        NativeEngine.setMonitor(false, 0f)
        NativeEngine.stop()
        _state.update {
            it.copy(running = false, levelDb = MIN_DB, calibration = when (it.calibration) {
                Calibration.Running -> Calibration.Idle
                else -> it.calibration
            })
        }
    }

    private fun restartIfRunning() {
        if (_state.value.running) {
            stop()
            start()
        }
    }

    fun setPreset(p: NativeEngine.InputPreset) {
        _state.update { it.copy(preset = p) }
        restartIfRunning()
    }

    fun setBufferBursts(n: Int) {
        _state.update { it.copy(bufferBursts = n.coerceIn(1, 8)) }
        restartIfRunning()
    }

    fun setMonitor(on: Boolean) {
        _state.update { it.copy(monitor = on && !it.monitorBlocked) }
        applyMonitor()
    }

    fun setGainDb(db: Float) {
        _state.update { it.copy(gainDb = db) }
        applyMonitor()
    }

    private fun applyMonitor() {
        val s = _state.value
        NativeEngine.setMonitor(s.monitor, 10f.pow(s.gainDb / 20f))
    }

    fun calibrate() {
        val info = _state.value.info ?: return
        if (!_state.value.running || info.sampleRate == 0) return
        calJob?.cancel()
        calJob = viewModelScope.launch {
            _state.update { it.copy(calibration = Calibration.Running) }
            val result = AudioRoutes.measure(info.sampleRate)
            if (result == null) {
                _state.update { it.copy(calibration = Calibration.Failed("The engine stopped before the recording finished")) }
                return@launch
            }
            val s = _state.value
            val route = "${s.outRoute?.name ?: "?"} → ${s.inRoute?.name ?: "?"}"
            val key = storeRoute(s)
            if (result is LatencyCalibration.Result.Measured && key != null) {
                latencies.add(key, LatencyStore.Entry(result.lagFrames, result.sampleRate, System.currentTimeMillis()))
                cachedKey = null // reload
            }
            _state.update { it.copy(calibration = Calibration.Done(result, route), saved = savedFor(key)) }
        }
    }

    private fun storeRoute(s: State) = AudioRoutes.key(s.outRoute, s.inRoute, s.info, s.bufferBursts)

    // The poll asks every 50 ms; only re-read the store when the route changes.
    private var cachedKey: LatencyStore.Route? = null
    private var cached: List<LatencyStore.Entry> = emptyList()

    private fun savedFor(key: LatencyStore.Route?): List<LatencyStore.Entry> {
        if (key == null) return emptyList()
        if (key != cachedKey) {
            cached = latencies.history(key)
            cachedKey = key
        }
        return cached
    }

    override fun onCleared() {
        stop()
    }

    companion object {
        const val MIN_DB = -60f
        const val POLL_MS = 50L
    }
}
