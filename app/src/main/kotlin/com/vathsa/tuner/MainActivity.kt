package com.vathsa.tuner

import android.Manifest
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vathsa.tuner.settings.MetronomeFace
import com.vathsa.tuner.ui.BackButton
import com.vathsa.tuner.ui.ConfirmDialog
import com.vathsa.tuner.ui.CreditsScreen
import com.vathsa.tuner.ui.HomeScreen
import com.vathsa.tuner.ui.MetronomeScreen
import com.vathsa.tuner.ui.MetronomeSettingsSheet
import com.vathsa.tuner.ui.PanelSheet
import com.vathsa.tuner.ui.PracticeLibraryScreen
import com.vathsa.tuner.ui.PracticePlayerScreen
import com.vathsa.tuner.ui.SettingsScreen
import com.vathsa.tuner.ui.TunerScreen
import com.vathsa.tuner.ui.TunerSettingsSheet
import com.vathsa.tuner.ui.TunerTheme
import com.vathsa.tuner.ui.TuningEditorScreen
import com.vathsa.tuner.ui.rememberMetronomeClock
import com.vathsa.tuner.ui.rememberPendulumState
import kotlinx.coroutines.launch

/** The fade from one screen to the next. */
private const val FADE_MS = 250

internal enum class Screen { Home, Tuner, Metronome, Practice, Settings, Credits, EditTuning }

/** Kept while the app runs, but not saved: the app always opens on the home screen. */
internal class NavigationViewModel : ViewModel() {
    var screen by mutableStateOf(Screen.Home)

    /** The tuner's or metronome's settings are open. Stays set while a tuning is edited, to come back to them. */
    var panel by mutableStateOf(false)
}

class MainActivity : ComponentActivity() {
    private val navigation: NavigationViewModel by viewModels()
    private val vm: TunerViewModel by viewModels()
    private val metronome: MetronomeViewModel by viewModels()
    private val practice: PracticeViewModel by viewModels()

    /** Leaving the app stops the metronome (no background playback yet); rotating doesn't. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            metronome.stop()
            practice.leave()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always light icons: the app is black whatever the phone's theme.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)

        // Only on a cold start, when the system splash has just shown the icon.
        val coldStart = savedInstanceState == null &&
            android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis() < 5_000
        // Our first frame redraws the splash exactly, so drop the splash at once instead of the
        // default cross-fade (which dims both for a few frames).
        if (android.os.Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener { it.remove() }
        setContent {
            var fromSplash by rememberSaveable { mutableStateOf(coldStart) }
            TunerTheme {
                // Which screen is showing, and which custom tuning is being edited (null = new).
                var screen by navigation::screen
                var panel by navigation::panel
                var editing by rememberSaveable { mutableStateOf<String?>(null) }
                // Back goes home from anywhere, except from the tuning editor, which goes to the tuner's
                // settings, and the credits, opened from the app's; at home it leaves the app as usual. A song that's open closes first.
                val goHome = { screen = Screen.Home }
                BackHandler(enabled = screen != Screen.Home) {
                    screen = when (screen) {
                        Screen.EditTuning -> Screen.Tuner
                        Screen.Credits -> Screen.Settings
                        else -> Screen.Home
                    }
                }
                val appSettings by vm.settings.collectAsStateWithLifecycle()
                val playing by metronome.playing.collectAsStateWithLifecycle()
                // One clock for both metronome tabs, so switching between them keeps the beat.
                val clock = rememberMetronomeClock(
                    sampleRate = metronome.sampleRate,
                    playing = playing,
                    prefs = appSettings.metronome,
                    position = metronome::position,
                    onBeatHeard = metronome::vibrate,
                )
                val pendulum = rememberPendulumState()
                LaunchedEffect(appSettings.keepScreenOn) {
                    val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    if (appSettings.keepScreenOn) window.addFlags(flag) else window.clearFlags(flag)
                }
                LaunchedEffect(screen) { if (screen != Screen.Metronome) metronome.stop() }
                var asked by rememberSaveable { mutableStateOf(false) }
                var permanentlyDenied by rememberSaveable { mutableStateOf(false) }
                // Practice wanted the mic, but only the Settings app can allow it.
                var micHelp by rememberSaveable { mutableStateOf(false) }

                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    vm.onPermissionChanged(granted)
                    // Denied and Android won't show the dialog again → only Settings can fix it.
                    permanentlyDenied = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                    if (permanentlyDenied && screen == Screen.Practice) micHelp = true
                }

                // Re-check on every resume, e.g. coming back from the Settings app.
                LifecycleResumeEffect(Unit) {
                    val granted = hasMicPermission()
                    vm.onPermissionChanged(granted)
                    if (granted) permanentlyDenied = false
                    onPauseOrDispose {}
                }

                // The tuner is no use without it, so it asks at once. Practice asks when you record.
                LaunchedEffect(screen) {
                    if (screen == Screen.Tuner && !asked && !hasMicPermission()) {
                        asked = true
                        launcher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                // While fading, the screen being left is still composed: it has to cope with its data changing.
                Crossfade(screen, animationSpec = tween(FADE_MS), label = "screen") { shown ->
                    when (shown) {
                        Screen.Home -> HomeScreen(
                            fromSplash = fromSplash,
                            onArrived = { fromSplash = false },
                            onTuner = { screen = Screen.Tuner },
                            onMetronome = { screen = Screen.Metronome },
                            onPractice = { screen = Screen.Practice },
                            onFilm = if (BuildConfig.DEBUG) {
                                // By name: the screen only exists in debug builds (src/debug).
                                {
                                    startActivity(
                                        Intent().setClassName(this@MainActivity, "com.vathsa.tuner.film.FilmActivity"),
                                        // An activity of its own, so Android does this fade.
                                        ActivityOptions.makeCustomAnimation(this@MainActivity, android.R.anim.fade_in, android.R.anim.fade_out).toBundle(),
                                    )
                                }
                            } else {
                                null
                            },
                            onSettings = { screen = Screen.Settings },
                        )
                        Screen.Tuner -> Box(Modifier.fillMaxSize()) {
                            // Collected only while the tuner shows: elsewhere (and in the background)
                            // the mic is released after the 2 s grace period.
                            val state by vm.state.collectAsStateWithLifecycle()
                            val tunings by vm.tunings.collectAsStateWithLifecycle()
                            TunerScreen(
                                state = state,
                                tunings = tunings,
                                onSelectTuning = vm::selectTuning,
                                onTarget = vm::setTarget,
                                onShowSettings = { panel = true },
                                onRequestPermission = { launcher.launch(Manifest.permission.RECORD_AUDIO) },
                                permanentlyDenied = permanentlyDenied,
                                onOpenSettings = ::openAppSettings,
                            )
                            Box(Modifier.fillMaxSize().safeDrawingPadding()) { BackButton(goHome) }
                        }
                        Screen.Metronome -> Box(Modifier.fillMaxSize()) {
                            val m = appSettings.metronome
                            val pendulumFace = m.face == MetronomeFace.Pendulum
                            // The pendulum's first click lands where its swing ends.
                            val startPendulum = {
                                metronome.start(clock.prepareStart(pendulum.releasePhase(), m.bpm.toDouble()))
                            }
                            MetronomeScreen(
                                prefs = m,
                                playing = playing,
                                clock = clock,
                                onBpm = metronome::setBpm,
                                onBeatsPerBar = metronome::setBeatsPerBar,
                                onCycleAccent = metronome::cycleAccent,
                                onTap = metronome::tap,
                                onToggle = {
                                    when {
                                        playing -> metronome.stop()
                                        pendulumFace -> startPendulum()
                                        else -> metronome.start(clock.prepareStart(0.0, m.bpm.toDouble()))
                                    }
                                },
                                onUpdate = metronome::update,
                                onShowSettings = { panel = true },
                                pendulum = if (pendulumFace) pendulum else null,
                                onRelease = startPendulum,
                                onStop = metronome::stop,
                                onFace = { f -> metronome.update { it.copy(face = f) } },
                            )
                            Box(Modifier.fillMaxSize().safeDrawingPadding()) { BackButton(goHome) }
                        }
                        Screen.Practice -> Box(Modifier.fillMaxSize()) {
                            // Releases the engine when switching away.
                            DisposableEffect(Unit) { onDispose { practice.leave() } }
                            val micGranted by vm.permission.collectAsStateWithLifecycle()
                            val player by practice.player.collectAsStateWithLifecycle()
                            // The engine runs while this screen shows (and comes back with the app).
                            LifecycleResumeEffect(micGranted) {
                                practice.enter(micGranted)
                                onPauseOrDispose {}
                            }
                            // Runs the action, or without the mic asks for that instead.
                            val withMic = { action: () -> Unit ->
                                when {
                                    micGranted -> action()
                                    permanentlyDenied -> micHelp = true
                                    else -> launcher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                            if (micHelp) {
                                ConfirmDialog(
                                    title = "Microphone access is off",
                                    text = "Songs play without it. To record, hear yourself or measure the timing, turn it on in Settings → Permissions.",
                                    confirm = "Open settings",
                                    onConfirm = { micHelp = false; openAppSettings() },
                                    onDismiss = { micHelp = false },
                                )
                            }
                            val p = player
                            if (p != null) {
                                BackHandler(onBack = practice::close)
                                val separating by StemService.state.collectAsStateWithLifecycle()
                                val failure by StemService.failure.collectAsStateWithLifecycle()
                                // Separating works without this; Android just hides its notification.
                                val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                                PracticePlayerScreen(
                                    player = p,
                                    inputDb = practice.inputDb,
                                    diagnostics = if (BuildConfig.DEBUG) practice.diagnostics else null,
                                    onPreset = practice::setPreset,
                                    onBufferBursts = practice::setBufferBursts,
                                    micGranted = micGranted,
                                    separating = separating,
                                    separateError = failure?.takeIf { it.songId == p.song.id }?.message,
                                    onSeparate = { stems ->
                                        practice.separate(stems)
                                        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                                        ) {
                                            askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    },
                                    onStopSeparating = practice::stopSeparating,
                                    onDiscardUnfinished = practice::discardUnfinished,
                                    onDeleteStems = practice::deleteStems,
                                    onPart = practice::setPart,
                                    onBack = practice::close,
                                    onTogglePlay = practice::togglePlay,
                                    onSeek = practice::seek,
                                    onSkip = practice::skip,
                                    onLoop = practice::setLoop,
                                    onToggleLoop = practice::toggleLoop,
                                    onClearLoop = practice::clearLoop,
                                    onTranspose = practice::setTranspose,
                                    onRecord = { withMic(practice::toggleRecord) },
                                    onDeleteTake = practice::deleteTake,
                                    onHearTake = practice::setHearTake,
                                    onTakeDb = practice::setTakeDb,
                                    onSongDb = practice::setSongDb,
                                    onMonitor = { on -> withMic { practice.setMonitor(on) } },
                                    onMonitorDb = practice::setMonitorDb,
                                    onMeasure = { withMic(practice::measureLatency) },
                                    onDismissMessage = practice::dismissMessage,
                                )
                            } else {
                                val songs by practice.library.songs.collectAsStateWithLifecycle()
                                val import by practice.import.collectAsStateWithLifecycle()
                                val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                                    if (uri != null) practice.importSong(uri)
                                }
                                PracticeLibraryScreen(
                                    songs = songs,
                                    library = practice.library,
                                    import = import,
                                    onAdd = { pick.launch(arrayOf("audio/*")) },
                                    onCancelImport = practice::cancelImport,
                                    onDismissError = practice::dismissImportError,
                                    onOpen = practice::open,
                                    onDelete = practice::delete,
                                )
                                Box(Modifier.fillMaxSize().safeDrawingPadding()) { BackButton(goHome) }
                            }
                        }
                        Screen.Settings -> {
                            SettingsScreen(
                                settings = appSettings,
                                onBack = goHome,
                                onSetKeepScreenOn = vm::setKeepScreenOn,
                                version = BuildConfig.VERSION_NAME,
                                onCredits = { screen = Screen.Credits },
                            )
                        }
                        Screen.Credits -> CreditsScreen { screen = Screen.Settings }
                        Screen.EditTuning -> {
                            val settings by vm.settings.collectAsStateWithLifecycle()
                            // Not looked up again after saving or deleting, or it would turn into "new" as it fades.
                            val original = remember(editing) { settings.customTunings.firstOrNull { it.name == editing } }
                            TuningEditorScreen(
                                original = original,
                                takenNames = vm.takenNames(original),
                                onBack = { screen = Screen.Tuner },
                                onSave = { t ->
                                    vm.saveCustomTuning(original, t)
                                    screen = Screen.Tuner
                                },
                                onDelete = original?.let { o ->
                                    {
                                        vm.deleteCustomTuning(o)
                                        screen = Screen.Tuner
                                    }
                                },
                            )
                        }
                    }
                }
                if (panel && screen == Screen.Tuner) {
                    PanelSheet({ panel = false }) {
                        TunerSettingsSheet(appSettings, vm::setA4, vm::setRememberTuning) { t ->
                            editing = t?.name
                            screen = Screen.EditTuning
                        }
                    }
                } else if (panel && screen == Screen.Metronome) {
                    PanelSheet({ panel = false }) {
                        MetronomeSettingsSheet(appSettings.metronome, metronome.canVibrate, metronome::update)
                    }
                }
            }
        }
    }

    /**
     * Debug and benchmark builds: time the pitch detector from adb, see [DetectorBenchmark]:
     * `adb shell am start -n com.vathsa.tuner.debug/com.vathsa.tuner.MainActivity --ez bench true`
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if ((BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "benchmark") && intent.getBooleanExtra("bench", false)) {
            vm.runBenchmark()
        }
    }

    private fun hasMicPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }
}
