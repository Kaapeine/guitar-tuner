package com.vathsa.tuner.film

import androidx.camera.video.Quality
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.ui.SectionLabel
import com.vathsa.tuner.ui.Segmented
import com.vathsa.tuner.ui.SwitchRow
import com.vathsa.tuner.ui.TextLo

/** [scale] is the bitrate needed, relative to 1080p. */
enum class Resolution(val label: String, val quality: Quality, val scale: Float) {
    HD("720p", Quality.HD, 0.5f),
    FHD("1080p", Quality.FHD, 1f),
    UHD("4K", Quality.UHD, 3f),
}

/**
 * How hard the picture is compressed, on the phone and then on the Mac: [bits] is the phone's bitrate
 * at 1080p30, and the Mac picks its own setting from the name (QUALITY in film-helper/sync.py).
 */
enum class Compression(val label: String, val bits: Int) {
    Small("Small", 5_000_000),
    Balanced("Balanced", 8_000_000),
    High("High", 16_000_000),
}

/** [fps] is held exactly; null leaves it to the camera: 30, or fewer in the dark. [scale] is the bitrate needed. */
enum class FrameRate(val label: String, val fps: Int?, val scale: Float) {
    Auto("Auto", null, 1f),
    Steady30("Steady 30", 30, 1f),
    Steady60("60", 60, 1.5f),
}

data class FilmSettings(
    val resolution: Resolution = Resolution.FHD,
    val compression: Compression = Compression.Balanced,
    val rate: FrameRate = FrameRate.Auto,
    /** The Mac keeps the phone's video and its own audio after syncing them. */
    val keepOriginals: Boolean = false,
)

/** What the chosen camera can do; [rates] are those it can do at the resolution in use. */
data class CameraAbility(
    val resolutions: List<Resolution> = listOf(Resolution.FHD),
    val rates: List<FrameRate> = listOf(FrameRate.Auto),
) {
    /** The nearest thing to [wanted]: the next resolution down, or failing that the smallest. */
    fun nearest(wanted: Resolution) = resolutions.lastOrNull { it <= wanted } ?: resolutions.firstOrNull() ?: Resolution.FHD

    fun nearest(wanted: FrameRate) = if (wanted in rates) wanted else FrameRate.Auto
}

fun videoBits(compression: Compression, resolution: Resolution, rate: FrameRate) =
    (compression.bits * resolution.scale * rate.scale).toInt()

@Composable
fun FilmSettingsSheet(state: FilmViewModel.State, onChange: (FilmSettings) -> Unit, onMirror: (Boolean) -> Unit) {
    val s = state.settings
    val camera = state.camera
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SectionLabel("Resolution")
        Segmented(camera.resolutions, camera.nearest(s.resolution), { it.label }) { onChange(s.copy(resolution = it)) }
        SectionLabel("Quality")
        Segmented(Compression.entries, s.compression, { it.label }) { onChange(s.copy(compression = it)) }
        Hint("Sets both the phone's recording and the computer's compression.")
        SectionLabel("Frames per second")
        Segmented(camera.rates, camera.nearest(s.rate), { it.label }) { onChange(s.copy(rate = it)) }
        Hint("Auto films up to 30, and slows down in dim light. A steady rate keeps fast playing smooth, but looks darker.")
        Spacer(Modifier.height(20.dp))
        SwitchRow("Mirror front camera", "Flip the front camera's video left to right", state.mirror, onMirror)
        SwitchRow(
            "Keep originals",
            "Leave the phone's video and the recorded audio on the computer too, instead of deleting them after a good sync",
            s.keepOriginals,
        ) { onChange(s.copy(keepOriginals = it)) }
        Hint("Room for about ${state.minutesFree} min on the phone. A take can be up to ${FilmViewModel.MAX_MINUTES} min.")
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 12.sp, color = TextLo, modifier = Modifier.padding(top = 8.dp))
}
