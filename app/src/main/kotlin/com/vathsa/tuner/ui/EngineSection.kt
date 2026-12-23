package com.vathsa.tuner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.dsp.LatencyCalibration
import com.vathsa.tuner.settings.LatencyStore
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow

/**
 * Debug builds: change the input preset and output buffer to see their effect on latency and
 * glitches, and see what the audio stack actually gave us.
 */
@Composable
fun EngineSection(
    diagnostics: StateFlow<PracticeViewModel.Diagnostics>,
    enabled: Boolean,
    onPreset: (NativeEngine.InputPreset) -> Unit,
    onBufferBursts: (Int) -> Unit,
) {
    val d by diagnostics.collectAsStateWithLifecycle()
    SectionLabel("Engine (debug)")
    Card {
        Column(Modifier.padding(16.dp)) {
            Text("Input preset", fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(bottom = 8.dp))
            Segmented(NativeEngine.InputPreset.entries, d.preset, { it.short }) { if (enabled && it != d.preset) onPreset(it) }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Output buffer", fontSize = 13.sp, color = TextLo, modifier = Modifier.weight(1f))
                StepButton("−", enabled = enabled && d.bufferBursts > 1) { onBufferBursts(d.bufferBursts - 1) }
                Text(
                    "${d.bufferBursts} burst${if (d.bufferBursts == 1) "" else "s"}",
                    fontSize = 14.sp,
                    color = TextHi,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
                StepButton("+", enabled = enabled && d.bufferBursts < PracticeViewModel.MAX_BURSTS) { onBufferBursts(d.bufferBursts + 1) }
            }
            for (line in listOfNotNull(d.lastMeasurement?.let(::measurementText), savedText(d.history))) {
                Text(line, fontSize = 12.sp, color = TextLo, modifier = Modifier.padding(top = 12.dp))
            }
            d.info?.takeIf { it.sampleRate > 0 }?.let { i ->
                Spacer(Modifier.height(16.dp))
                InfoLines(i)
            }
        }
    }
}

private fun measurementText(r: LatencyCalibration.Result) = when (r) {
    is LatencyCalibration.Result.Measured ->
        "Measured ${r.lagFrames} frames at ${r.sampleRate} Hz · copies ${r.lags.joinToString()}"
    is LatencyCalibration.Result.NotHeard ->
        "Not heard: clarity ${String.format(Locale.US, "%.1f", r.peakToMedian)}"
    is LatencyCalibration.Result.Inconsistent ->
        "Copies disagree: ${r.lags.joinToString { String.format(Locale.US, "%.1f ms", it * 1000.0 / r.sampleRate) }}"
}

/** Earlier results on this route and settings, so drift between engine restarts shows. */
private fun savedText(saved: List<LatencyStore.Entry>): String? {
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
                Text(v, fontSize = 13.sp, color = TextHi)
            }
        }
    }
}
