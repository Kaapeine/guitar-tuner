package com.vathsa.tuner

import android.app.Application
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vathsa.tuner.audio.MetronomePlayer
import com.vathsa.tuner.dsp.Accent
import com.vathsa.tuner.dsp.MetronomeRenderer
import com.vathsa.tuner.dsp.TapTempo
import com.vathsa.tuner.settings.MetronomePrefs
import com.vathsa.tuner.settings.Settings
import com.vathsa.tuner.settings.SettingsStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MetronomeViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore.get(app)
    private val player = MetronomePlayer(app)
    private val tapTempo = TapTempo()
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java)

    /** Everything the metronome plays is in [Settings.metronome], so it's all remembered. */
    val settings: StateFlow<Settings> = store.settings
    val playing: StateFlow<Boolean> = player.playing
    val sampleRate get() = player.sampleRate
    val canVibrate get() = vibrator?.hasVibrator() == true

    init {
        // Push every settings change into the renderer and player (they read it live).
        viewModelScope.launch {
            store.settings.collect { s ->
                val m = s.metronome
                with(player.renderer) {
                    bpm = m.bpm.toDouble()
                    pattern = m.pattern
                    trainer = m.trainer.takeIf { m.trainerOn }
                    gapBars = m.gapBars.takeIf { m.gapOn }
                    sound = m.sound
                    boost = m.boost
                }
                player.ignoreAudioFocus = m.ignoreAudioFocus
                player.latencyMs = m.latencyMs
            }
        }
    }

    private fun edit(transform: (MetronomePrefs) -> MetronomePrefs) =
        store.update { it.copy(metronome = transform(it.metronome)) }

    fun setBpm(bpm: Int) = edit {
        it.copy(bpm = bpm.coerceIn(MetronomeRenderer.MIN_BPM.toInt(), MetronomeRenderer.MAX_BPM.toInt()))
    }

    fun setBeatsPerBar(n: Int) = edit { it.copy(pattern = MetronomeRenderer.resize(it.pattern, n)) }

    /** Tap a beat dot: loud → normal → mute. */
    fun cycleAccent(beat: Int) = edit { m ->
        m.copy(pattern = m.pattern.mapIndexed { i, a -> if (i == beat) a.next() else a })
    }

    fun update(transform: (MetronomePrefs) -> MetronomePrefs) = edit(transform)

    fun tap() {
        tapTempo.tap(SystemClock.uptimeMillis())?.let { setBpm(it.roundToInt()) }
    }

    /** Starts with the first click [firstBeatDelayFrames] in (e.g. once the pendulum lands). */
    fun start(firstBeatDelayFrames: Double = 0.0) = player.start(firstBeatDelayFrames)

    fun stop() = player.stop()

    /** What's being heard right now; poll it once per display frame. */
    fun position(): MetronomePlayer.Position? = player.position()

    /** A short buzz for [beat], if vibration is on. Call when the beat is heard. */
    fun vibrate(beat: MetronomeRenderer.Beat) {
        val m = settings.value.metronome
        val v = vibrator ?: return
        if (!m.vibrate || !beat.audible) return
        val ms = if (beat.accent == Accent.Loud) 35L else 20L
        val amplitude = if (v.hasAmplitudeControl()) (m.vibrationStrength * 255 / 100).coerceIn(1, 255)
        else VibrationEffect.DEFAULT_AMPLITUDE
        val effect = VibrationEffect.createOneShot(ms, amplitude)
        // Media usage: not silenced by "touch vibration" off, like a game's rumble.
        if (Build.VERSION.SDK_INT >= 33) {
            v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        }
    }

    override fun onCleared() = player.stop()
}
