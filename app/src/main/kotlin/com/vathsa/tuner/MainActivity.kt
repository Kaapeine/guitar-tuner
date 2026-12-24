package com.vathsa.tuner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.ui.TextHi
import com.vathsa.tuner.ui.TextLo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.BackHandler
import com.vathsa.tuner.ui.LissajousIntro
import com.vathsa.tuner.ui.MetronomeScreen
import com.vathsa.tuner.ui.PracticeLibraryScreen
import com.vathsa.tuner.ui.PracticePlayerScreen
import com.vathsa.tuner.ui.Tool
import com.vathsa.tuner.ui.MenuButton
import com.vathsa.tuner.ui.AppDrawer
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import com.vathsa.tuner.settings.MetronomeFace
import androidx.compose.foundation.layout.safeDrawingPadding
import com.vathsa.tuner.ui.rememberPendulumState
import com.vathsa.tuner.ui.rememberMetronomeClock
import com.vathsa.tuner.ui.MetronomeSettingsSheet
import com.vathsa.tuner.ui.PanelSheet
import com.vathsa.tuner.ui.SettingsScreen
import com.vathsa.tuner.ui.TunerSettingsSheet
import com.vathsa.tuner.ui.TunerScreen
import com.vathsa.tuner.ui.TuningEditorScreen
import com.vathsa.tuner.ui.TunerTheme

internal enum class Screen { Tuner, Metronome, Practice, Settings, EditTuning }

private fun Tool.screen() = when (this) {
    Tool.Tuner -> Screen.Tuner
    Tool.Metronome -> Screen.Metronome
    Tool.Practice -> Screen.Practice
}

/** Kept while the app runs, but not saved: the app always opens on the tuner. */
internal class NavigationViewModel : ViewModel() {
    var screen by mutableStateOf(Screen.Tuner)

    /** The tuner's or metronome's settings are open. Stays set while a tuning is edited, to come back to them. */
    var panel by mutableStateOf(false)
}

class MainActivity : ComponentActivity() {
    private val navigation: NavigationViewModel by viewModels()
    private val vm: TunerViewModel by viewModels()
    private val metronome: MetronomeViewModel by viewModels()
    private val practice: PracticeViewModel by viewModels()

    /** The tool (or [OPEN_SETTINGS]) picked in the Film screen's sidebar, until it's shown. */
    private val toOpen = MutableStateFlow<String?>(null)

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
        if (savedInstanceState == null) toOpen.value = intent.getStringExtra(EXTRA_OPEN)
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
            var intro by rememberSaveable { mutableStateOf(coldStart) }
            TunerTheme {
                // Which screen is showing, and which custom tuning is being edited (null = new).
                var screen by navigation::screen
                var panel by navigation::panel
                var editing by rememberSaveable { mutableStateOf<String?>(null) }
                // The tool the app's Settings were opened from, to go back to.
                var settingsFrom by rememberSaveable { mutableStateOf(Screen.Tuner) }
                val showSettings = { settingsFrom = screen; screen = Screen.Settings }
                // Sidebar: opened by the menu button only; swiping it open from the edge would
                // fight the dial and pendulum drags. Once open, it can be swiped shut.
                val drawer = rememberDrawerState(DrawerValue.Closed)
                val scope = rememberCoroutineScope()
                val openDrawer: () -> Unit = { scope.launch { drawer.open() } }
                BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
                // Back closes Settings, and goes from the editor to the tuner's settings; on a tool it leaves the app as usual.
                BackHandler(enabled = screen == Screen.Settings || screen == Screen.EditTuning) {
                    screen = if (screen == Screen.EditTuning) Screen.Tuner else settingsFrom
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
                // The metronome never plays alongside the tuner.
                LaunchedEffect(screen) {
                    if (screen == Screen.Tuner || screen == Screen.Practice) metronome.stop()
                }
                val selectTool = { t: Tool ->
                    screen = t.screen()
                    panel = false
                    scope.launch { drawer.close() }
                    Unit
                }
                val open by toOpen.collectAsStateWithLifecycle()
                LaunchedEffect(open) {
                    val name = open ?: return@LaunchedEffect
                    if (name == OPEN_SETTINGS) {
                        if (screen != Screen.Settings && screen != Screen.EditTuning) showSettings()
                    } else {
                        Tool.entries.firstOrNull { it.name == name }?.let(selectTool)
                    }
                    toOpen.value = null
                }
                var asked by rememberSaveable { mutableStateOf(false) }
                var permanentlyDenied by rememberSaveable { mutableStateOf(false) }

                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    vm.onPermissionChanged(granted)
                    // Denied and Android won't show the dialog again → only Settings can fix it.
                    permanentlyDenied = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                }

                // Re-check on every resume, e.g. coming back from the Settings app.
                LifecycleResumeEffect(Unit) {
                    val granted = hasMicPermission()
                    vm.onPermissionChanged(granted)
                    if (granted) permanentlyDenied = false
                    onPauseOrDispose {}
                }

                LaunchedEffect(Unit) {
                    if (!asked && !hasMicPermission()) {
                        asked = true
                        launcher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }

                val currentTool = Tool.entries.firstOrNull { it.screen() == screen } ?: Tool.entries.first { it.screen() == settingsFrom }
                ModalNavigationDrawer(
                    drawerState = drawer,
                    gesturesEnabled = drawer.isOpen,
                    scrimColor = Color.Black.copy(alpha = 0.7f),
                    drawerContent = {
                        AppDrawer(
                            current = currentTool,
                            onTool = selectTool,
                            onSettings = {
                                scope.launch { drawer.close() }
                                showSettings()
                            },
                            onFilm = if (BuildConfig.DEBUG) {
                                {
                                    scope.launch { drawer.close() }
                                    // By name: the screen only exists in debug builds (src/debug).
                                    startActivity(
                                        Intent().setClassName(this@MainActivity, "com.vathsa.tuner.film.FilmActivity")
                                            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    },
                ) {
                when (screen) {
                    Screen.Tuner -> Box(Modifier.fillMaxSize()) {
                        // Collected only while the tuner shows: elsewhere (and in the background)
                        // the mic is released after the 2 s grace period.
                        val state by vm.state.collectAsStateWithLifecycle()
                        val tunings by vm.tunings.collectAsStateWithLifecycle()
                        TunerScreen(
                            state = state,
                            tunings = tunings,
                            onSelectTuning = vm::selectTuning,
                            onShowSettings = { panel = true },
                            onRequestPermission = { launcher.launch(Manifest.permission.RECORD_AUDIO) },
                            permanentlyDenied = permanentlyDenied,
                            onOpenSettings = ::openAppSettings,
                        )
                        Box(Modifier.fillMaxSize().safeDrawingPadding()) { MenuButton(openDrawer) }
                    }
                    Screen.Metronome -> Box(Modifier.fillMaxSize()) {
                        val m = appSettings.metronome
                        // The pendulum is Pro; without it the dial shows whatever was saved.
                        val pendulumFace = m.face == MetronomeFace.Pendulum && appSettings.pro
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
                            pro = appSettings.pro,
                            onFace = { f -> metronome.update { it.copy(face = f) } },
                        )
                        Box(Modifier.fillMaxSize().safeDrawingPadding()) { MenuButton(openDrawer) }
                    }
                    Screen.Practice -> Box(Modifier.fillMaxSize()) {
                        // Releases the engine when switching away.
                        DisposableEffect(Unit) { onDispose { practice.leave() } }
                        val micGranted by vm.permission.collectAsStateWithLifecycle()
                        val player by practice.player.collectAsStateWithLifecycle()
                        // The engine runs while this screen shows (and comes back with the app).
                        LifecycleResumeEffect(micGranted) {
                            if (micGranted) practice.enter()
                            onPauseOrDispose {}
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
                                onRecord = practice::toggleRecord,
                                onDeleteTake = practice::deleteTake,
                                onHearTake = practice::setHearTake,
                                onTakeDb = practice::setTakeDb,
                                onSongDb = practice::setSongDb,
                                onMonitor = practice::setMonitor,
                                onMonitorDb = practice::setMonitorDb,
                                onMeasure = practice::measureLatency,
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
                                micGranted = micGranted,
                                onRequestPermission = { launcher.launch(Manifest.permission.RECORD_AUDIO) },
                                onAdd = { pick.launch(arrayOf("audio/*")) },
                                onCancelImport = practice::cancelImport,
                                onDismissError = practice::dismissImportError,
                                onOpen = practice::open,
                                onDelete = practice::delete,
                            )
                            Box(Modifier.fillMaxSize().safeDrawingPadding()) { MenuButton(openDrawer) }
                        }
                    }
                    Screen.Settings -> {
                        SettingsScreen(
                            settings = appSettings,
                            onBack = { screen = settingsFrom },
                            onSetKeepScreenOn = vm::setKeepScreenOn,
                            onSetPro = if (BuildConfig.DEBUG) vm::setPro else null,
                        )
                    }
                    Screen.EditTuning -> {
                        val settings by vm.settings.collectAsStateWithLifecycle()
                        val original = settings.customTunings.firstOrNull { it.name == editing }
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
                if (intro) LissajousIntro { intro = false }
            }
        }
    }

    /**
     * Debug and benchmark builds: time the pitch detector from adb, see [DetectorBenchmark]:
     * `adb shell am start -n com.vathsa.tuner.debug/com.vathsa.tuner.MainActivity --ez bench true`
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_OPEN)?.let { toOpen.value = it }
        if ((BuildConfig.DEBUG || BuildConfig.BUILD_TYPE == "benchmark") && intent.getBooleanExtra("bench", false)) {
            vm.runBenchmark()
        }
    }

    private fun hasMicPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    companion object {
        /** Intent extra: a [Tool]'s name, or [OPEN_SETTINGS]. */
        const val EXTRA_OPEN = "open"
        const val OPEN_SETTINGS = "Settings"
    }
}
