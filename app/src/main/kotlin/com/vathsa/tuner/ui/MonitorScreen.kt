package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.MonitorViewModel
import com.vathsa.tuner.MonitorViewModel.Calibration
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.dsp.LatencyCalibration
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Hear yourself through headphones, measure the round-trip latency, and see what the audio
 * stack actually gave us. The diagnostics are here while the native engine is new; they'll move
 * behind a debug section once song practice is built on top.
 */
@Composable
fun MonitorScreen(
    state: MonitorViewModel.State,
    micGranted: Boolean,
    onRequestPermission: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onMonitor: (Boolean) -> Unit,
    onGainDb: (Float) -> Unit,
    onCalibrate: () -> Unit,
    onPreset: (NativeEngine.InputPreset) -> Unit,
    onBufferBursts: (Int) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)
            .padding(top = TopBarHeight).verticalScroll(rememberScrollState()),
    ) {
        if (!micGranted) {
            Text("Monitoring needs microphone access.", color = TextHi, modifier = Modifier.padding(vertical = 16.dp))
            PillButton("Allow microphone", primary = true, onClick = onRequestPermission)
            return@Column
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            PillButton(if (state.running) "Stop" else "Start", primary = !state.running) {
                if (state.running) onStop() else onStart()
            }
            Spacer(Modifier.padding(horizontal = 8.dp))
            Text(
                listOfNotNull(state.outRoute?.name, state.inRoute?.name).joinToString(" · ").ifEmpty { "Not running" },
                color = TextLo,
                fontSize = 14.sp,
            )
        }
        state.error?.let { Text(it, color = TextHi, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }

        SectionLabel("Input level")
        LevelMeter(state.levelDb)

        SectionLabel("Monitor")
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SwitchRow(
                    "Hear yourself",
                    if (state.monitorBlocked) "Plug in wired or USB headphones: through the speaker it would feed back"
                    else "Wired or USB headphones. Bluetooth adds too much delay",
                    state.monitor,
                ) { onMonitor(it) }
                HorizontalDivider(color = Surface2)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                    Text("Volume", fontSize = 14.sp, color = TextLo)
                    Slider(
                        value = state.gainDb,
                        onValueChange = onGainDb,
                        valueRange = -24f..12f,
                        colors = SliderDefaults.colors(thumbColor = TextHi, activeTrackColor = TextHi, inactiveTrackColor = Surface2),
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                    Text(String.format(Locale.US, "%+.0f dB", state.gainDb), fontSize = 14.sp, color = TextHi)
                }
            }
        }

        SectionLabel("Round-trip latency")
        Card {
            Column(Modifier.padding(16.dp)) {
                Text(calibrationText(state.calibration), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextHi)
                calibrationDetail(state.calibration)?.let {
                    Text(it, fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(top = 4.dp))
                }
                savedText(state.saved)?.let {
                    Text(it, fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
                PillButton(
                    "Measure",
                    enabled = state.running && state.calibration != Calibration.Running,
                    onClick = onCalibrate,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Plays three chirps and listens for them. On the speaker, keep the room quiet. " +
                        "For headphones, hold an earcup against the phone's mic.",
                    fontSize = 13.sp,
                    color = TextLo,
                )
            }
        }

        SectionLabel("Engine")
        Card {
            Column(Modifier.padding(16.dp)) {
                Text("Input preset", fontSize = 14.sp, color = TextLo, modifier = Modifier.padding(bottom = 8.dp))
                Segmented(NativeEngine.InputPreset.entries, state.preset, { it.short }, onPreset)
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Output buffer", fontSize = 14.sp, color = TextLo, modifier = Modifier.weight(1f))
                    StepButton("−", enabled = state.bufferBursts > 1) { onBufferBursts(state.bufferBursts - 1) }
                    Text(
                        "${state.bufferBursts} burst${if (state.bufferBursts == 1) "" else "s"}",
                        color = TextHi,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    StepButton("+", enabled = state.bufferBursts < 8) { onBufferBursts(state.bufferBursts + 1) }
                }
                state.info?.takeIf { it.sampleRate > 0 }?.let { i ->
                    Spacer(Modifier.height(16.dp))
                    InfoLines(i)
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun LevelMeter(db: Float) {
    val frac = ((db - MonitorViewModel.MIN_DB) / -MonitorViewModel.MIN_DB).coerceIn(0f, 1f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.weight(1f).height(10.dp)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(Surface2, cornerRadius = r)
            drawRoundRect(TextHi, size = Size(size.width * frac, size.height), cornerRadius = r)
        }
        Text(
            if (db <= MonitorViewModel.MIN_DB) "−∞" else "${db.roundToInt()} dB",
            fontSize = 13.sp,
            color = TextLo,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

private fun calibrationText(c: Calibration) = when (c) {
    Calibration.Idle -> "Not measured"
    Calibration.Running -> "Listening…"
    is Calibration.Failed -> "Failed"
    is Calibration.Done -> when (val r = c.result) {
        is LatencyCalibration.Result.Measured -> String.format(Locale.US, "%.1f ms", r.ms)
        is LatencyCalibration.Result.NotHeard -> "Didn't hear it"
        is LatencyCalibration.Result.Inconsistent -> "Inconsistent"
    }
}

private fun calibrationDetail(c: Calibration): String? = when (c) {
    is Calibration.Failed -> c.message
    is Calibration.Done -> when (val r = c.result) {
        is LatencyCalibration.Result.Measured ->
            "${c.route}: ${r.lagFrames} frames at ${r.sampleRate} Hz · copies ${r.lags.joinToString()}"
        is LatencyCalibration.Result.NotHeard ->
            "Turn the volume up or move the mic closer. Clarity ${String.format(Locale.US, "%.1f", r.peakToMedian)}"
        is LatencyCalibration.Result.Inconsistent ->
            "Copies disagree: ${r.lags.joinToString { String.format(Locale.US, "%.1f ms", it * 1000.0 / r.sampleRate) }}"
    }
    else -> null
}

/** Earlier results on this route and settings, so drift between engine restarts shows. */
private fun savedText(saved: List<com.vathsa.tuner.settings.LatencyStore.Entry>): String? {
    if (saved.isEmpty()) return null
    val ms = saved.map { it.ms }
    val list = ms.joinToString(", ") { String.format(Locale.US, "%.1f", it) }
    val spread = ms.max() - ms.min()
    return if (saved.size == 1) "Saved for this route: $list ms"
    else String.format(Locale.US, "Last %d on this route: %s ms (spread %.1f ms)", saved.size, list, spread)
}

@Composable
private fun InfoLines(i: NativeEngine.Info) {
    fun yn(b: Boolean) = if (b) "yes" else "no"
    fun ms(v: Double?) = v?.let { String.format(Locale.US, "%.1f ms", it) } ?: "n/a"
    val lines = listOf(
        "API" to "${i.apiName} · ${i.sampleRate} Hz",
        "Output" to "burst ${i.outFramesPerBurst} · buffer ${i.outBufferSize}/${i.outBufferCapacity} · ${i.outChannels} ch",
        "Output MMAP / exclusive / low-latency" to "${yn(i.outMMap)} / ${yn(i.outExclusive)} / ${yn(i.outLowLatency)}",
        "Input" to "burst ${i.inFramesPerBurst} · preset ${i.inputPreset}",
        "Input MMAP / exclusive / low-latency" to "${yn(i.inMMap)} / ${yn(i.inExclusive)} / ${yn(i.inLowLatency)}",
        "Reported latency out + in" to "${ms(i.outLatencyMs)} + ${ms(i.inLatencyMs)}",
        "Glitches (xruns) out / in" to "${i.outXRuns} / ${i.inXRuns}",
        "Callbacks short of input" to "${i.inputShortCallbacks}",
        "Restarts (route changes)" to "${i.restarts}",
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((k, v) in lines) {
            Column {
                Text(k, fontSize = 12.sp, color = TextLo)
                Text(v, fontSize = 14.sp, color = TextHi)
            }
        }
    }
}
