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
import android.view.OrientationEventListener
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.core.CameraSelector
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.vathsa.tuner.film.FilmViewModel.Link
import com.vathsa.tuner.film.FilmViewModel.Phase
import com.vathsa.tuner.ui.ConfirmDialog
import com.vathsa.tuner.ui.Lamp
import com.vathsa.tuner.ui.OutlineButton
import com.vathsa.tuner.ui.PillButton
import com.vathsa.tuner.ui.PillShape
import com.vathsa.tuner.ui.ScreenHeader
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
        LaunchedEffect(Unit) { if (!allowed) ask.launch(permissions.toTypedArray()) }
        LifecycleResumeEffect(Unit) {
            allowed = granted()
            onPauseOrDispose {}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            ScreenHeader("Film", onBack = ::finish) { MacStatus(s) }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (allowed) {
                    Camera(s.front, s.mirror)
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
    private fun Camera(front: Boolean, mirror: Boolean) {
        val context = LocalContext.current
        val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
        LaunchedEffect(front, mirror) {
            capture = null
            val provider = ProcessCameraProvider.awaitInstance(context)
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
                .setTargetVideoEncodingBitRate(FilmViewModel.VIDEO_BITS)
                .apply {
                    val hevc = MediaFormat.MIMETYPE_VIDEO_HEVC
                    if (hevc in Recorder.getSupportedVideoMimeTypes()) setVideoMimeType(hevc)
                }
                .build()
            val video = VideoCapture.Builder(recorder)
                .setMirrorMode(if (mirror) MirrorMode.MIRROR_MODE_ON_FRONT_ONLY else MirrorMode.MIRROR_MODE_OFF)
                .setTargetRotation(rotation)
                .build()
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            provider.unbindAll()
            provider.bindToLifecycle(
                this@FilmActivity,
                if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                video,
            )
            capture = video
        }
        AndroidView({ view }, Modifier.fillMaxSize())
    }

    @Composable
    private fun Below(s: FilmViewModel.State, allowed: Boolean) {
        var discard by remember { mutableStateOf(false) }
        val hint = when (s.link) {
            Link.Searching -> "Looking for the Mac. Start Film Helper there, on the same Wi-Fi."
            Link.NotAnswering -> "Found ${s.macName}, but it isn't answering. If macOS asks whether Python may accept connections, allow it."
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
                Option(if (s.front) "Selfie" else "Rear", latched = false, enabled = idle) { vm.setFront(!s.front) }
                RecordButton(
                    filming = !idle,
                    enabled = allowed && s.phase != Phase.Stopping && (!idle || s.link == Link.Ready),
                ) { vm.toggle(capture) }
                Option("Mirror", latched = s.mirror, enabled = idle && s.front) { vm.setMirror(!s.mirror) }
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
                text = "The Mac doesn't have these videos. They'll be deleted from the phone for good.",
                confirm = "Discard",
                onConfirm = { discard = false; vm.discardWaiting() },
                onDismiss = { discard = false },
            )
        }
    }
}

@Composable
private fun MacStatus(s: FilmViewModel.State) {
    Row(Modifier.padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Lamp(s.link == Link.Ready, 8.dp)
        Spacer(Modifier.width(8.dp))
        Text(if (s.link == Link.Ready) "Mac connected" else "No Mac", fontSize = 12.sp, color = TextLo)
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

@Composable
private fun Option(label: String, latched: Boolean, enabled: Boolean, onClick: () -> Unit) {
    OutlineButton(onClick, Modifier.width(96.dp), shape = PillShape, enabled = enabled, latched = latched) {
        Text(label, fontSize = 13.sp, color = TextHi, modifier = Modifier.padding(vertical = 10.dp))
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
