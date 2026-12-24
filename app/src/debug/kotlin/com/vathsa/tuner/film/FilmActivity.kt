package com.vathsa.tuner.film

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.ExperimentalMimeTypeApi
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.vathsa.tuner.MainActivity
import com.vathsa.tuner.film.FilmViewModel.Link
import com.vathsa.tuner.film.FilmViewModel.Phase
import com.vathsa.tuner.ui.AppDrawer
import com.vathsa.tuner.ui.ConfirmDialog
import com.vathsa.tuner.ui.GearIcon
import com.vathsa.tuner.ui.Lamp
import com.vathsa.tuner.ui.MenuButton
import com.vathsa.tuner.ui.OutlineButton
import com.vathsa.tuner.ui.PanelSheet
import com.vathsa.tuner.ui.PillButton
import com.vathsa.tuner.ui.TextHi
import com.vathsa.tuner.ui.TextLo
import com.vathsa.tuner.ui.TunerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug builds only. Films a take while the Mac records Ableton; see [FilmViewModel].
 *
 * From adb: `am start -n com.vathsa.tuner.debug/com.vathsa.tuner.film.FilmActivity`, with
 * `--es pair CODE` to pair or `--ez film true` to start and stop.
 */
class FilmActivity : ComponentActivity() {
    private val vm: FilmViewModel by viewModels()

    /** Null until the camera is bound. */
    private var capture: VideoCapture<Recorder>? = null

    /** Which way up the phone is held: the screen stays portrait, but the video shouldn't. */
    private var rotation = Surface.ROTATION_0
    private val orientation by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                rotation = when (degrees) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                if (vm.state.value.phase == Phase.Idle) capture?.targetRotation = rotation
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { vm.connect() } }
        setContent { TunerTheme { Screen() } }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        intent.getStringExtra("pair")?.let(vm::pair)
        if (intent.getBooleanExtra("film", false)) vm.toggle(capture)
    }

    override fun onStart() {
        super.onStart()
        orientation.enable()
    }

    /** The camera can't be used in the background, so leaving ends the take. */
    override fun onStop() {
        super.onStop()
        orientation.disable()
        vm.stop()
    }

    private val permissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 37) add("android.permission.ACCESS_LOCAL_NETWORK")
    }

    private fun granted() = permissions.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    @Composable
    private fun Screen() {
        val s by vm.state.collectAsStateWithLifecycle()
        var allowed by remember { mutableStateOf(granted()) }
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = granted() }
        var settings by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { if (!allowed) ask.launch(permissions.toTypedArray()) }
        LifecycleResumeEffect(Unit) {
            allowed = granted()
            onPauseOrDispose {}
        }
        val drawer = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
        ModalNavigationDrawer(
            drawerState = drawer,
            gesturesEnabled = drawer.isOpen,
            scrimColor = Color.Black.copy(alpha = 0.7f),
            drawerContent = {
                AppDrawer(
                    current = null,
                    onTool = { leaveFor(it.name) },
                    onSettings = { leaveFor(MainActivity.OPEN_SETTINGS) },
                    onFilm = { scope.launch { drawer.close() } },
                )
            },
        ) { Content(s, allowed, onMenu = { scope.launch { drawer.open() } }, onSettings = { settings = true }) }
        // Filming can also start from adb, with the sheet open.
        if (settings && s.phase == Phase.Idle) {
            PanelSheet({ settings = false }) { FilmSettingsSheet(s, vm::setSettings, vm::setMirror) }
        }
    }

    /** To another tool, or the app's settings, on the main screen. */
    private fun leaveFor(screen: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN, screen)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        )
        finish() // opened from adb, there may be no main screen underneath
    }

    @Composable
    private fun Content(s: FilmViewModel.State, allowed: Boolean, onMenu: () -> Unit, onSettings: () -> Unit) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                val idle = s.phase == Phase.Idle
                // Leaving ends the take, so not while filming.
                MenuButton(onMenu, Modifier.padding(start = 4.dp).alpha(if (idle) 1f else 0.4f), enabled = idle)
                Spacer(Modifier.weight(1f))
                MacStatus(s)
                IconButton(
                    onClick = onSettings,
                    enabled = s.phase == Phase.Idle,
                    modifier = Modifier.alpha(if (s.phase == Phase.Idle) 1f else 0.4f).semantics { contentDescription = "Film settings" },
                ) { GearIcon() }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (allowed) {
                    Camera(s)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Note("Filming needs the camera and the microphone.")
                        PillButton("Open settings", primary = true) {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                        }
                    }
                }
            }
            Below(s, allowed)
        }
    }

    @Composable
    private fun Camera(s: FilmViewModel.State) {
        val context = LocalContext.current
        val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
        val wanted = s.settings
        LaunchedEffect(s.front, s.mirror, wanted.resolution, wanted.compression, wanted.rate) {
            capture = null
            val provider = ProcessCameraProvider.awaitInstance(context)
            val selector = if (s.front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val info = provider.getCameraInfo(selector)
            val supported = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
            val resolutions = Resolution.entries.filter { it.quality in supported }
            val resolution = CameraAbility(resolutions).nearest(wanted.resolution)
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            // Asked of this exact combination: a camera may do 60 at 1080p but not at 4K.
            val auto = video(resolution, videoBits(wanted.compression, resolution, FrameRate.Auto), s.mirror, null)
            val ranges = try {
                info.getSupportedFrameRateRanges(SessionConfig(listOf(preview, auto)))
            } catch (e: IllegalArgumentException) {
                Log.i(FilmViewModel.TAG, "couldn't ask about frame rates: $e")
                emptySet()
            }
            val ability = CameraAbility(resolutions, FrameRate.entries.filter { it.fps == null || Range(it.fps, it.fps) in ranges })
            vm.setCamera(ability)
            val rate = ability.nearest(wanted.rate)
            val bits = videoBits(wanted.compression, resolution, rate)
            Log.i(FilmViewModel.TAG, "camera: $ability; using $resolution, $rate, $bits b/s")
            val video = if (rate.fps == null) auto else video(resolution, bits, s.mirror, Range(rate.fps, rate.fps))
            provider.unbindAll()
            provider.bindToLifecycle(this@FilmActivity, selector, preview, video)
            capture = video
        }
        AndroidView({ view }, Modifier.fillMaxSize())
    }

    /** With no [rate], CameraX picks one: 30, or fewer in the dark. */
    @OptIn(ExperimentalMimeTypeApi::class)
    private fun video(resolution: Resolution, bits: Int, mirror: Boolean, rate: Range<Int>?): VideoCapture<Recorder> {
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(resolution.quality, FallbackStrategy.lowerQualityOrHigherThan(resolution.quality)))
            .setTargetVideoEncodingBitRate(bits)
            .apply {
                val hevc = MediaFormat.MIMETYPE_VIDEO_HEVC
                if (hevc in Recorder.getSupportedVideoMimeTypes()) setVideoMimeType(hevc)
            }
            .build()
        return VideoCapture.Builder(recorder)
            .setMirrorMode(if (mirror) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF)
            .setTargetRotation(rotation)
            .apply { if (rate != null) setTargetFrameRate(rate) }
            .build()
    }

    @Composable
    private fun Below(s: FilmViewModel.State, allowed: Boolean) {
        var discard by remember { mutableStateOf(false) }
        val hint = when (s.link) {
            Link.Searching -> "Looking for the computer. Start Film Helper there, on the same Wi-Fi."
            Link.NotAnswering -> "Found ${s.macName}, but it isn't answering. If it asks whether Python may accept connections, allow it there."
            Link.NeedsCode -> "Type the pairing code shown in Film Helper on ${s.macName}."
            Link.Ready -> null
        }
        if (s.phase == Phase.Filming) Timer(s.since) else (s.message ?: hint)?.let { Note(it) }
        if (s.link == Link.NeedsCode) {
            if (s.message != null) hint?.let { Note(it) }
            CodeField(vm::pair)
        } else {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val idle = s.phase == Phase.Idle
                Spacer(Modifier.size(52.dp)) // keeps the record button in the middle
                RecordButton(
                    filming = !idle,
                    enabled = allowed && s.phase != Phase.Stopping && (!idle || s.link == Link.Ready),
                ) { vm.toggle(capture) }
                OutlineButton(
                    { vm.setFront(!s.front) },
                    Modifier.size(52.dp).semantics { contentDescription = if (s.front) "Switch to the rear camera" else "Switch to the front camera" },
                    enabled = idle,
                ) { SwitchCameraIcon() }
            }
        }
        Text(
            if (s.waiting > 0 && s.phase == Phase.Idle) "${s.waiting} not sent yet · tap to discard" else "Room for about ${s.minutesFree} min",
            fontSize = 12.sp,
            color = TextLo,
            modifier = Modifier
                .clickable(enabled = s.waiting > 0 && s.phase == Phase.Idle) { discard = true }
                .padding(12.dp),
        )
        if (discard) {
            ConfirmDialog(
                title = "Discard unsent takes?",
                text = "The computer doesn't have these videos. They'll be deleted from the phone for good.",
                confirm = "Discard",
                onConfirm = { discard = false; vm.discardWaiting() },
                onDismiss = { discard = false },
            )
        }
    }
}

@Composable
private fun MacStatus(s: FilmViewModel.State) {
    Row(Modifier.padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Lamp(s.link == Link.Ready, 8.dp)
        Spacer(Modifier.width(8.dp))
        Text(if (s.link == Link.Ready) "Computer connected" else "No computer", fontSize = 12.sp, color = TextLo)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, fontSize = 13.sp, color = TextHi, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
}

@Composable
private fun Timer(since: Long) {
    var now by remember { mutableLongStateOf(since) }
    LaunchedEffect(since) { while (true) { now = SystemClock.elapsedRealtime(); delay(200) } }
    val seconds = (now - since).coerceAtLeast(0) / 1000
    Note("%d:%02d".format(seconds / 60, seconds % 60))
}

@Composable
private fun CodeField(onPair: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = code,
            onValueChange = { new -> code = new.filter(Char::isDigit).take(6) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.width(140.dp),
        )
        Spacer(Modifier.width(12.dp))
        PillButton("Pair", primary = true, enabled = code.length == 6) { onPair(code) }
    }
}

/** Two arrows chasing each other around a lens. */
@Composable
private fun SwitchCameraIcon() {
    Canvas(Modifier.size(24.dp)) {
        val line = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val r = size.minDimension / 2 - 2.dp.toPx()
        val head = 3.5.dp.toPx()
        drawCircle(TextHi, 3.dp.toPx(), style = line)
        for (turn in listOf(0f, 180f)) rotate(turn) {
            // Clockwise over the top, ending at the right with the head pointing down.
            drawArc(TextHi, 200f, 160f, false, Offset(center.x - r, center.y - r), Size(r * 2, r * 2), style = line)
            drawPath(
                Path().apply {
                    moveTo(center.x + r - head, center.y - head)
                    lineTo(center.x + r, center.y)
                    lineTo(center.x + r + head * 0.55f, center.y - head)
                },
                TextHi,
                style = line,
            )
        }
    }
}

/** The usual camera button: a red dot in a ring, which becomes a square while filming. */
@Composable
private fun RecordButton(filming: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(76.dp)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .border(3.dp, TextHi, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (filming) "Stop filming" else "Start filming" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(if (filming) 30.dp else 60.dp).clip(if (filming) RoundedCornerShape(6.dp) else CircleShape).background(Color(0xFFE53935)))
    }
}
