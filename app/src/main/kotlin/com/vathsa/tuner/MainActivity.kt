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
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vathsa.tuner.ui.TunerScreen
import com.vathsa.tuner.ui.TunerTheme

class MainActivity : ComponentActivity() {
    private val vm: TunerViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Keep the screen awake while tuning.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            TunerTheme {
                // Stops collecting (→ mic released) when the app is in the background.
                val state by vm.state.collectAsStateWithLifecycle()
                val recording by vm.recording.collectAsStateWithLifecycle()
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

                TunerScreen(
                    state = state,
                    tunings = vm.tunings,
                    onSelectTuning = vm::selectTuning,
                    onRequestPermission = { launcher.launch(Manifest.permission.RECORD_AUDIO) },
                    permanentlyDenied = permanentlyDenied,
                    onOpenSettings = ::openAppSettings,
                    onRecord = if (BuildConfig.DEBUG) vm::toggleRecording else null,
                    recording = recording,
                )
            }
        }
    }

    /**
     * Debug builds only: toggle the REC capture from adb, e.g.
     * `adb shell am start -n com.vathsa.tuner.debug/com.vathsa.tuner.MainActivity --ez rec true`
     * (run once to start, again to stop and save).
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (BuildConfig.DEBUG && intent.getBooleanExtra("rec", false)) vm.toggleRecording()
    }

    private fun hasMicPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }
}
