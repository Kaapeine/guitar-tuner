package com.vathsa.tuner

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vathsa.tuner.audio.SongLibrary
import com.vathsa.tuner.audio.StemModel
import com.vathsa.tuner.audio.StemSeparator
import com.vathsa.tuner.dsp.Stem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Separates one song at a time into stems, in the foreground (with a notification) so it keeps
 * going with the screen off. Downloads the model first if needed. It waits when the phone gets
 * hot, and stops (keeping its progress) when memory or battery run low.
 */
class StemService : Service() {
    private class Stop(message: String) : Exception(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var notified = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                _state.update { it?.copy(stopping = true) }
                job?.cancel() ?: stopSelf()
            }
            ACTION_START -> start(intent)
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        val song = SongLibrary.get(this).songs.value.find { it.id == intent.getStringExtra(EXTRA_SONG) }
        val stems = intent.getStringArrayExtra(EXTRA_STEMS)?.map(Stem::valueOf).orEmpty()
        // Every startForegroundService must be answered with startForeground.
        try {
            // Not ServiceCompat: it drops the media processing type.
            val n = notification(_state.value)
            when {
                Build.VERSION.SDK_INT >= 35 -> startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
                Build.VERSION.SDK_INT >= 29 -> startForeground(NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                else -> startForeground(NOTIFICATION, n)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start in the foreground", e)
            song?.let { _failure.value = Failure(it.id, "Android wouldn't start the job. Try again later") }
            stopSelf()
            return
        }
        if (job?.isActive == true) return
        if (song == null || stems.isEmpty()) {
            stopSelf()
            return
        }
        _failure.value = null
        _state.value = State(song.id, song.title, "Starting")
        job = scope.launch {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tuner:stems")
            lock.acquire(MAX_RUN_MS)
            try {
                work(song, stems)
            } catch (_: CancellationException) {
                // Stopped by the user; progress is kept.
            } catch (e: Throwable) {
                Log.w(TAG, "Separation failed", e)
                _failure.value = Failure(song.id, e.message ?: "Couldn't separate this song")
            } finally {
                if (lock.isHeld) lock.release()
                _state.value = null
                ServiceCompat.stopForeground(this@StemService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private suspend fun work(song: SongLibrary.Song, stems: List<Stem>) {
        val ctx = currentCoroutineContext()
        val library = SongLibrary.get(this)
        val model = StemModel(this)
        if (!model.downloaded) {
            show { it.copy(label = "Downloading the model", progress = 0f) }
            var last = -1
            model.download { p ->
                ctx.ensureActive()
                val pct = (p * 100).toInt()
                if (pct != last) {
                    last = pct
                    show { it.copy(label = "Downloading the model", progress = p) }
                }
            }
        }
        if (memory().availMem < START_FREE_BYTES) throw Stop("Not enough free memory. Close some apps and try again")
        var began = 0L
        var waitedMs = 0L
        StemSeparator(library.pcmFile(song), song.frames, library.stemWorkDir(song), stems) { library.stemFile(song, it) }.run(
            model.file,
            checkpoint = {
                ctx.ensureActive()
                val t = SystemClock.elapsedRealtime()
                guard()
                waitedMs += SystemClock.elapsedRealtime() - t
            },
        ) { p ->
            if (p.phase == StemSeparator.Phase.Separating && began == 0L) {
                began = SystemClock.elapsedRealtime()
                waitedMs = 0
            }
            val eta = if (p.ranNow > 0) {
                ((SystemClock.elapsedRealtime() - began - waitedMs) / p.ranNow * (p.total - p.done) / 1000).toInt()
            } else {
                null
            }
            show {
                it.copy(
                    label = when (p.phase) {
                        StemSeparator.Phase.Preparing -> "Preparing"
                        StemSeparator.Phase.Separating -> "Separating"
                        StemSeparator.Phase.Saving -> "Saving"
                    },
                    progress = if (p.phase == StemSeparator.Phase.Separating) p.done.toFloat() / p.total else null,
                    etaSeconds = if (p.phase == StemSeparator.Phase.Separating) eta else null,
                )
            }
        }
    }

    private fun memory() = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    /** Throws to stop on low memory or battery; waits while the phone is hot. */
    private suspend fun guard() {
        val m = memory()
        if (m.lowMemory || m.availMem < RUN_FREE_BYTES) throw Stop("Stopped: the phone is low on memory. Close some apps and continue")
        var hot = false
        while (currentCoroutineContext().isActive) {
            val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = b?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 100
            val charging = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            if (level < MIN_BATTERY && !charging) throw Stop("Stopped: the battery is low. Charge the phone and continue")
            val celsius = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
            // Once hot, wait until it's properly cooler, so it doesn't stop and start.
            hot = isHot(celsius, limit = if (hot) COOL_C else HOT_C, headroomLimit = if (hot) 0.8f else 0.95f)
            show { it.copy(waiting = hot) }
            if (!hot) return
            delay(HEAT_POLL_MS)
        }
        currentCoroutineContext().ensureActive()
    }

    private var headroom = Float.NaN
    private var headroomAt = 0L

    private fun isHot(batteryC: Float, limit: Float, headroomLimit: Float): Boolean {
        if (batteryC >= limit) return true
        val pm = getSystemService(PowerManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) {
            // 1.0 is where Android starts severe throttling. It can't be asked more than every 10 s.
            val now = SystemClock.elapsedRealtime()
            if (now - headroomAt > 11_000) {
                headroomAt = now
                headroom = pm.getThermalHeadroom(0)
            }
            // Preferred over the thermal status, which was seen stuck at "severe" on a cool Phone (2a).
            if (!headroom.isNaN()) return headroom >= headroomLimit
        }
        return Build.VERSION.SDK_INT >= 29 && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL
    }

    // Android limits how long these services run per day (6 hours).
    override fun onTimeout(startId: Int, fgsType: Int) {
        _state.value?.let { _failure.value = Failure(it.songId, "Android stopped the job. Continue it later") }
        job?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
    }

    private fun show(change: (State) -> State) {
        _state.update { it?.let(change) }
        val s = _state.value ?: return
        if (s.text == notified) return
        notified = s.text
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(s))
    }

    private fun notification(s: State?): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Separating songs", NotificationManager.IMPORTANCE_LOW),
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_stems)
            .setContentTitle(s?.title ?: getString(R.string.app_name))
            .setContentText(s?.text ?: "Starting…")
            .setProgress(100, ((s?.progress ?: 0f) * 100).roundToInt(), s?.progress == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags))
            .addAction(0, "Stop", PendingIntent.getService(this, 1, Intent(this, StemService::class.java).setAction(ACTION_STOP), flags))
            .build()
    }

    data class State(
        val songId: String,
        val title: String,
        val label: String,
        val progress: Float? = null,
        val etaSeconds: Int? = null,
        /** Paused until the phone cools down. */
        val waiting: Boolean = false,
        val stopping: Boolean = false,
    ) {
        val text: String
            get() = when {
                stopping -> "Stopping…"
                waiting -> "Waiting for the phone to cool down"
                else -> buildString {
                    append(label)
                    append("…")
                    progress?.let { append(" ${(it * 100).toInt()}%") }
                    etaSeconds?.let { append(if (it < 90) " · about a minute left" else " · about ${(it / 60f).roundToInt()} min left") }
                }
            }
    }

    data class Failure(val songId: String, val message: String)

    companion object {
        private const val TAG = "StemService"
        private const val CHANNEL = "stems"
        private const val NOTIFICATION = 1
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_SONG = "song"
        private const val EXTRA_STEMS = "stems"
        private const val MAX_RUN_MS = 6 * 60 * 60 * 1000L

        // It peaks at ~1.1 GB (measured).
        private const val START_FREE_BYTES = 1_900_000_000L
        private const val RUN_FREE_BYTES = 500_000_000L
        private const val MIN_BATTERY = 15
        private const val HOT_C = 42f
        private const val COOL_C = 39f
        private const val HEAT_POLL_MS = 15_000L

        private val _state = MutableStateFlow<State?>(null)

        /** The job that's running, or null. */
        val state: StateFlow<State?> = _state.asStateFlow()

        private val _failure = MutableStateFlow<Failure?>(null)

        /** Why the last job ended early. */
        val failure: StateFlow<Failure?> = _failure.asStateFlow()

        fun dismissFailure() {
            _failure.value = null
        }

        fun start(context: Context, song: SongLibrary.Song, stems: List<Stem>) {
            if (_state.value != null) return
            ContextCompat.startForegroundService(
                context,
                Intent(context, StemService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_SONG, song.id)
                    .putExtra(EXTRA_STEMS, stems.map { it.name }.toTypedArray()),
            )
        }

        fun stop(context: Context) {
            if (_state.value == null) return
            context.startService(Intent(context, StemService::class.java).setAction(ACTION_STOP))
        }
    }
}
