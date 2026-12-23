package com.vathsa.tuner.film

import android.annotation.SuppressLint
import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * One take: the Mac starts recording, the phone films, both stop, and the video goes to the Mac to
 * be synced. A video stays on the phone until the Mac confirms it has an identical copy.
 */
class FilmViewModel(app: Application) : AndroidViewModel(app) {
    enum class Link { Searching, NotAnswering, NeedsCode, Ready }
    enum class Phase { Idle, Starting, Filming, Stopping }

    data class State(
        val link: Link = Link.Searching,
        val macName: String = "",
        val phase: Phase = Phase.Idle,
        /** [SystemClock.elapsedRealtime] when filming began. */
        val since: Long = 0,
        /** What's happening to the last take, or what went wrong. */
        val message: String? = null,
        /** Takes the Mac doesn't have yet. */
        val waiting: Int = 0,
        val front: Boolean = true,
        val mirror: Boolean = false,
        val minutesFree: Int = 0,
    )

    private val prefs = app.getSharedPreferences("film", Application.MODE_PRIVATE)
    private val link = MacLink(app)
    private val dir = File(app.filesDir, "film").apply { mkdirs() }
    private val sending = Mutex()
    private var mac: Mac? = null
    private var recording: Recording? = null
    private var stopWanted = false

    private val _state = MutableStateFlow(
        State(front = prefs.getBoolean("front", true), mirror = prefs.getBoolean("mirror", false)),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    init { refreshFiles() }

    /** Looks for the Mac, and keeps checking on it, for as long as the screen shows. */
    suspend fun connect() {
        link.discover().catch { e -> say(e.message) }.collectLatest { found ->
            mac = found
            _state.update { it.copy(link = Link.Searching, macName = found?.name.orEmpty()) }
            while (found != null) {
                if (_state.value.phase == Phase.Idle) check(found)
                delay(5_000)
            }
        }
    }

    private suspend fun check(m: Mac) {
        val now = try {
            link.check(m)
            Link.Ready
        } catch (e: MacError) {
            if (e.status == 401) Link.NeedsCode else Link.NotAnswering
        } catch (e: IOException) {
            Log.i(TAG, "no answer from ${m.host}:${m.port}: $e")
            Link.NotAnswering
        }
        _state.update { it.copy(link = now) }
        if (now == Link.Ready && _state.value.waiting > 0) viewModelScope.launch { sendWaiting() }
    }

    fun pair(code: String) {
        val m = mac ?: return
        viewModelScope.launch {
            try {
                link.pair(m, code.trim())
                say(null)
            } catch (e: IOException) {
                say(if (e is MacError) e.message else "Couldn't reach the Mac")
            }
            check(m)
        }
    }

    fun setFront(on: Boolean) = option("front", on) { it.copy(front = on) }

    fun setMirror(on: Boolean) = option("mirror", on) { it.copy(mirror = on) }

    private fun option(key: String, on: Boolean, change: (State) -> State) {
        if (_state.value.phase != Phase.Idle) return
        prefs.edit().putBoolean(key, on).apply()
        _state.update(change)
    }

    fun toggle(capture: VideoCapture<Recorder>?) {
        when (_state.value.phase) {
            Phase.Idle -> if (capture != null) start(capture)
            Phase.Starting, Phase.Filming -> stop()
            Phase.Stopping -> {}
        }
    }

    private fun start(capture: VideoCapture<Recorder>) {
        val m = mac
        if (m == null || _state.value.link != Link.Ready) return say("Connect to the Mac first")
        stopWanted = false
        _state.update { it.copy(phase = Phase.Starting, message = null) }
        viewModelScope.launch {
            // The Mac first, so its audio covers the whole video.
            val take = try {
                link.startTake(m)
            } catch (e: IOException) {
                _state.update { it.copy(phase = Phase.Idle) }
                return@launch say(if (e is MacError) e.message else "Couldn't reach the Mac")
            }
            if (stopWanted) return@launch finish(take, null)
            film(capture, take)
        }
    }

    @SuppressLint("MissingPermission") // the screen only offers filming once both are granted
    private fun film(capture: VideoCapture<Recorder>, take: String) {
        val app = getApplication<Application>()
        val file = File(dir, "$take.mp4")
        try {
            recording = capture.output.prepareRecording(app, FileOutputOptions.Builder(file).build())
                .withAudioEnabled() // only used to line the take up
                .start(ContextCompat.getMainExecutor(app)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            Log.i(TAG, "$take: filming")
                            _state.update { it.copy(phase = Phase.Filming, since = SystemClock.elapsedRealtime()) }
                            if (stopWanted) recording?.stop()
                        }
                        is VideoRecordEvent.Finalize -> {
                            recording = null
                            Log.i(TAG, "$take: finalized, error ${event.error}, ${file.length()} bytes")
                            val problem = when {
                                event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA || file.length() == 0L -> {
                                    file.delete()
                                    "Nothing was filmed"
                                }
                                event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "The phone is full, so filming stopped"
                                else -> null
                            }
                            viewModelScope.launch { finish(take, problem) }
                        }
                    }
                }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "couldn't film", e)
            viewModelScope.launch { finish(take, "The camera couldn't start") }
        }
    }

    fun stop() {
        stopWanted = true
        if (_state.value.phase == Phase.Filming) {
            _state.update { it.copy(phase = Phase.Stopping) }
            recording?.stop()
        }
    }

    private suspend fun finish(take: String, problem: String?) {
        // If this is lost, the Mac stops when the video arrives.
        try { mac?.let { link.stopTake(it, take) } } catch (e: IOException) { Log.i(TAG, "stop not delivered: $e") }
        refreshFiles()
        _state.update { it.copy(phase = Phase.Idle, message = problem) }
        sendWaiting()
    }

    private fun files() = dir.listFiles { f -> f.name.endsWith(".mp4") }.orEmpty().sortedBy { it.name }

    private fun refreshFiles() {
        val free = dir.usableSpace / (VIDEO_BITS / 8 * 60L)
        _state.update { it.copy(waiting = files().size, minutesFree = free.toInt()) }
    }

    /** Sends every take the Mac doesn't have, oldest first. */
    private suspend fun sendWaiting() {
        if (!sending.tryLock()) return
        try {
            for (file in files()) {
                // The one being filmed now isn't finished.
                if (_state.value.phase != Phase.Idle) return
                val m = mac ?: return
                val take = file.nameWithoutExtension
                try {
                    link.result(m, take) // fails here, before a long upload, if the Mac won't take it
                    link.send(m, take, file) { p -> say("Sending… ${(p * 100).toInt()}%") }
                    file.delete()
                    refreshFiles()
                    try {
                        awaitResult(m, take)
                    } catch (e: IOException) {
                        Log.i(TAG, "$take: sent, result unknown: $e")
                        say("Sent. Look for the result on the Mac.")
                    }
                } catch (e: MacError) {
                    say(e.message)
                    if (e.status == 401) return
                } catch (e: IOException) {
                    Log.i(TAG, "$take: not sent: $e")
                    return say("Couldn't send the take. It's safe on the phone, and will be sent when the Mac answers.")
                }
            }
        } finally {
            refreshFiles()
            sending.unlock()
        }
    }

    private suspend fun awaitResult(m: Mac, take: String) {
        while (true) {
            val r = link.result(m, take)
            when (r.optString("state")) {
                "done" -> return say(
                    if (r.optBoolean("weak")) "On the Mac, but the sync may be off: the phone could barely hear you"
                    else "Synced and saved on the Mac",
                )
                "error" -> return say(r.optString("message"))
                "syncing" -> if (_state.value.phase == Phase.Idle) say("The Mac is syncing…")
                else -> return say("Sent to the Mac")
            }
            delay(1_000)
        }
    }

    /** Deletes takes that were never sent. */
    fun discardWaiting() {
        if (_state.value.phase != Phase.Idle || !sending.tryLock()) return
        try { files().forEach { it.delete() } } finally { sending.unlock() }
        refreshFiles()
        say(null)
    }

    private fun say(text: String?) = _state.update { it.copy(message = text) }

    companion object {
        const val TAG = "Film"

        /** About half the stock camera's: the Mac compresses the result further anyway. */
        const val VIDEO_BITS = 8_000_000
    }
}
