package com.vathsa.tuner.settings

import android.content.Context
import android.content.SharedPreferences
import com.vathsa.tuner.dsp.Accent
import com.vathsa.tuner.dsp.ClickSound
import com.vathsa.tuner.dsp.CustomTunings
import com.vathsa.tuner.dsp.GapBars
import com.vathsa.tuner.dsp.MetronomeRenderer
import com.vathsa.tuner.dsp.Note
import com.vathsa.tuner.dsp.SpeedTrainer
import com.vathsa.tuner.dsp.Tuning
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * @property a4Hz reference pitch for A4; every note's target is computed from it.
 * @property rememberTuning start in the last-used tuning instead of chromatic.
 * @property lastTuning name of the last-selected tuning (null = chromatic). Saved always,
 *   so turning [rememberTuning] on later picks up the current one.
 * @property keepScreenOn keep the display awake while the app is open.
 * @property pro Pro features unlocked. Until Play Billing is in, only a debug-build switch
 *   sets it.
 * @property lastTool the tool to open in ("Tuner" / "Metronome").
 */
data class Settings(
    val a4Hz: Int = Note.A4_DEFAULT.toInt(),
    val rememberTuning: Boolean = false,
    val lastTuning: String? = null,
    val customTunings: List<Tuning> = emptyList(),
    val keepScreenOn: Boolean = true,
    val metronome: MetronomePrefs = MetronomePrefs(),
    val pro: Boolean = false,
    val lastTool: String = "Tuner",
)

/** How the metronome is shown. The pendulum is Pro. */
enum class MetronomeFace { Dial, Pendulum }

/**
 * @property trainer / [gapBars] keep their numbers while switched off ([trainerOn], [gapOn]),
 *   so turning one back on restores the last setup.
 * @property latencyMs shifts the beat flash and vibration later (+) or earlier (−) relative
 *   to the sound, for outputs that misreport their delay (some Bluetooth headphones).
 * @property ignoreAudioFocus play alongside other audio instead of pausing it.
 * @property vibrationStrength 0..100 %.
 */
data class MetronomePrefs(
    val bpm: Int = 120,
    val pattern: List<Accent> = MetronomeRenderer.defaultPattern(4),
    val trainerOn: Boolean = false,
    val trainer: SpeedTrainer = SpeedTrainer(),
    val gapOn: Boolean = false,
    val gapBars: GapBars = GapBars(),
    val sound: ClickSound = ClickSound.Classic,
    val boost: Boolean = false,
    val latencyMs: Int = 0,
    val ignoreAudioFocus: Boolean = false,
    val vibrate: Boolean = false,
    val vibrationStrength: Int = 60,
    val face: MetronomeFace = MetronomeFace.Dial,
) {
    val beatsPerBar get() = pattern.size

    companion object {
        const val LATENCY_MAX_MS = 300
    }
}

/**
 * App settings in SharedPreferences, exposed as a [StateFlow]. Writes are applied in the
 * background. One instance per process ([get]): every write saves the whole snapshot, so two
 * instances would overwrite each other's changes.
 */
class SettingsStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    fun update(transform: (Settings) -> Settings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        val m = next.metronome
        prefs.edit()
            .putInt(KEY_A4, next.a4Hz)
            .putBoolean(KEY_REMEMBER, next.rememberTuning)
            .putString(KEY_LAST_TUNING, next.lastTuning)
            .putString(KEY_CUSTOM, CustomTunings.encode(next.customTunings))
            .putBoolean(KEY_SCREEN_ON, next.keepScreenOn)
            .putInt(KEY_BPM, m.bpm)
            .putString(KEY_PATTERN, MetronomeRenderer.encode(m.pattern))
            .putBoolean(KEY_TRAINER_ON, m.trainerOn)
            .putInt(KEY_TRAINER_STEP, m.trainer.stepBpm)
            .putInt(KEY_TRAINER_EVERY, m.trainer.everyBars)
            .putInt(KEY_TRAINER_TARGET, m.trainer.targetBpm)
            .putBoolean(KEY_GAP_ON, m.gapOn)
            .putInt(KEY_GAP_PLAY, m.gapBars.playBars)
            .putInt(KEY_GAP_MUTE, m.gapBars.muteBars)
            .putString(KEY_SOUND, m.sound.name)
            .putBoolean(KEY_BOOST, m.boost)
            .putInt(KEY_LATENCY, m.latencyMs)
            .putBoolean(KEY_IGNORE_FOCUS, m.ignoreAudioFocus)
            .putBoolean(KEY_VIBRATE, m.vibrate)
            .putInt(KEY_VIBRATION, m.vibrationStrength)
            .putString(KEY_FACE, m.face.name)
            .putBoolean(KEY_PRO, next.pro)
            .putString(KEY_LAST_TOOL, next.lastTool)
            .apply()
    }

    private fun load(): Settings {
        val d = MetronomePrefs()
        return Settings(
            a4Hz = prefs.getInt(KEY_A4, Note.A4_DEFAULT.toInt()).coerceIn(CustomTunings.A4_MIN, CustomTunings.A4_MAX),
            rememberTuning = prefs.getBoolean(KEY_REMEMBER, false),
            lastTuning = prefs.getString(KEY_LAST_TUNING, null),
            customTunings = CustomTunings.decode(prefs.getString(KEY_CUSTOM, "") ?: ""),
            keepScreenOn = prefs.getBoolean(KEY_SCREEN_ON, true),
            metronome = MetronomePrefs(
                bpm = prefs.getInt(KEY_BPM, d.bpm)
                    .coerceIn(MetronomeRenderer.MIN_BPM.toInt(), MetronomeRenderer.MAX_BPM.toInt()),
                pattern = MetronomeRenderer.decode(prefs.getString(KEY_PATTERN, null))
                    // Before per-beat accents, only the bar length was stored.
                    ?: MetronomeRenderer.defaultPattern(prefs.getInt(KEY_BEATS_OLD, 4)),
                trainerOn = prefs.getBoolean(KEY_TRAINER_ON, false),
                trainer = SpeedTrainer(
                    stepBpm = prefs.int(KEY_TRAINER_STEP, d.trainer.stepBpm, 1..20),
                    everyBars = prefs.int(KEY_TRAINER_EVERY, d.trainer.everyBars, 1..16),
                    targetBpm = prefs.int(
                        KEY_TRAINER_TARGET, d.trainer.targetBpm,
                        MetronomeRenderer.MIN_BPM.toInt()..MetronomeRenderer.MAX_BPM.toInt(),
                    ),
                ),
                gapOn = prefs.getBoolean(KEY_GAP_ON, false),
                gapBars = GapBars(
                    playBars = prefs.int(KEY_GAP_PLAY, d.gapBars.playBars, 1..16),
                    muteBars = prefs.int(KEY_GAP_MUTE, d.gapBars.muteBars, 1..16),
                ),
                sound = ClickSound.entries.firstOrNull { it.name == prefs.getString(KEY_SOUND, null) } ?: d.sound,
                boost = prefs.getBoolean(KEY_BOOST, false),
                latencyMs = prefs.int(KEY_LATENCY, 0, -MetronomePrefs.LATENCY_MAX_MS..MetronomePrefs.LATENCY_MAX_MS),
                ignoreAudioFocus = prefs.getBoolean(KEY_IGNORE_FOCUS, false),
                vibrate = prefs.getBoolean(KEY_VIBRATE, false),
                vibrationStrength = prefs.int(KEY_VIBRATION, d.vibrationStrength, 1..100),
                face = MetronomeFace.entries.firstOrNull { it.name == prefs.getString(KEY_FACE, null) } ?: d.face,
            ),
            pro = prefs.getBoolean(KEY_PRO, false),
            lastTool = prefs.getString(KEY_LAST_TOOL, null) ?: "Tuner",
        )
    }

    private fun SharedPreferences.int(key: String, default: Int, range: IntRange) =
        getInt(key, default).coerceIn(range)

    companion object {
        @Volatile private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore =
            instance ?: synchronized(this) {
                instance ?: SettingsStore(context.applicationContext).also { instance = it }
            }

        private const val KEY_A4 = "a4_hz"
        const val KEY_REMEMBER = "remember_tuning"
        const val KEY_LAST_TUNING = "last_tuning"
        const val KEY_CUSTOM = "custom_tunings"
        private const val KEY_SCREEN_ON = "keep_screen_on"
        private const val KEY_BPM = "metronome_bpm"
        private const val KEY_BEATS_OLD = "beats_per_bar"
        private const val KEY_PATTERN = "accent_pattern"
        private const val KEY_TRAINER_ON = "trainer_on"
        private const val KEY_TRAINER_STEP = "trainer_step"
        private const val KEY_TRAINER_EVERY = "trainer_every"
        private const val KEY_TRAINER_TARGET = "trainer_target"
        private const val KEY_GAP_ON = "gap_on"
        private const val KEY_GAP_PLAY = "gap_play"
        private const val KEY_GAP_MUTE = "gap_mute"
        private const val KEY_SOUND = "click_sound"
        private const val KEY_BOOST = "volume_boost"
        private const val KEY_LATENCY = "latency_ms"
        private const val KEY_IGNORE_FOCUS = "ignore_audio_focus"
        private const val KEY_VIBRATE = "vibrate"
        private const val KEY_VIBRATION = "vibration_strength"
        private const val KEY_FACE = "metronome_face"
        private const val KEY_PRO = "pro"
        private const val KEY_LAST_TOOL = "last_tool"
    }
}
