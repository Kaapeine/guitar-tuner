package com.vathsa.tuner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.dsp.ClickSound
import com.vathsa.tuner.dsp.CustomTunings
import com.vathsa.tuner.dsp.Tuning
import com.vathsa.tuner.settings.MetronomePrefs
import com.vathsa.tuner.settings.Settings
import kotlin.math.roundToInt

/** Common reference pitches, offered as one-tap choices. */
private val A4_PRESETS = listOf(432, 440, 442)

@Composable
fun SettingsScreen(
    settings: Settings,
    canVibrate: Boolean,
    onBack: () -> Unit,
    onSetA4: (Int) -> Unit,
    onSetRememberTuning: (Boolean) -> Unit,
    onSetKeepScreenOn: (Boolean) -> Unit,
    onMetronome: ((MetronomePrefs) -> MetronomePrefs) -> Unit,
    /** Debug builds only: unlock Pro without billing, for testing. Null hides it. */
    onSetPro: ((Boolean) -> Unit)?,
    onEditTuning: (Tuning?) -> Unit,
) {
    val m = settings.metronome
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader("Settings", onBack)

        SectionLabel("Reference pitch")
        Card {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StepButton("−", enabled = settings.a4Hz > CustomTunings.A4_MIN) { onSetA4(settings.a4Hz - 1) }
                    Text(
                        "A4 = ${settings.a4Hz} Hz",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextHi,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    StepButton("+", enabled = settings.a4Hz < CustomTunings.A4_MAX) { onSetA4(settings.a4Hz + 1) }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    for (hz in A4_PRESETS) PillButton("$hz", primary = hz == settings.a4Hz) { onSetA4(hz) }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "The pitch every note is tuned against. 440 Hz is standard; some orchestras use 442, and some players prefer 432.",
                    fontSize = 13.sp,
                    color = TextLo,
                )
            }
        }

        SectionLabel("General")
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SwitchRow(
                    "Remember last tuning",
                    "Open in the tuning you used last, instead of chromatic",
                    settings.rememberTuning,
                    onSetRememberTuning,
                )
                HorizontalDivider(color = Surface2)
                SwitchRow(
                    "Keep screen awake",
                    "While the app is open. If the screen turns off, the metronome stops",
                    settings.keepScreenOn,
                    onSetKeepScreenOn,
                )
            }
        }

        SectionLabel("Metronome")
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text("Beat sound", fontSize = 16.sp, color = TextHi, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
                Segmented(ClickSound.entries, m.sound, { it.label }) { s -> onMetronome { it.copy(sound = s) } }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = Surface2)
                SwitchRow("Volume boost", "Louder clicks, for playing along with an amp or drums", m.boost) { on ->
                    onMetronome { it.copy(boost = on) }
                }
                if (canVibrate) {
                    HorizontalDivider(color = Surface2)
                    SwitchRow("Vibrate on each beat", null, m.vibrate) { on -> onMetronome { it.copy(vibrate = on) } }
                    if (m.vibrate) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                            Text("Strength", fontSize = 14.sp, color = TextLo)
                            Slider(
                                value = m.vibrationStrength.toFloat(),
                                onValueChange = { v -> onMetronome { it.copy(vibrationStrength = v.roundToInt()) } },
                                valueRange = 1f..100f,
                                colors = SliderDefaults.colors(
                                    thumbColor = TextHi,
                                    activeTrackColor = TextHi,
                                    inactiveTrackColor = Surface2,
                                ),
                                modifier = Modifier.weight(1f).padding(start = 16.dp),
                            )
                        }
                    }
                }
                HorizontalDivider(color = Surface2)
                SwitchRow(
                    "Play over other audio",
                    "Keep music playing under the clicks instead of pausing it",
                    m.ignoreAudioFocus,
                ) { on -> onMetronome { it.copy(ignoreAudioFocus = on) } }
                HorizontalDivider(color = Surface2)
                Text("Latency correction", fontSize = 16.sp, color = TextHi, modifier = Modifier.padding(top = 12.dp))
                Text(
                    "If the flash or vibration comes before you hear the click (some Bluetooth headphones), move it later.",
                    fontSize = 13.sp,
                    color = TextLo,
                )
                Stepper(
                    "Visuals",
                    when {
                        m.latencyMs > 0 -> "+${m.latencyMs} ms"
                        else -> "${m.latencyMs} ms"
                    },
                    canDown = m.latencyMs > -MetronomePrefs.LATENCY_MAX_MS,
                    canUp = m.latencyMs < MetronomePrefs.LATENCY_MAX_MS,
                    step = 10,
                ) { d -> onMetronome { it.copy(latencyMs = it.latencyMs + d) } }
                Spacer(Modifier.height(8.dp))
            }
        }

        if (onSetPro != null) {
            SectionLabel("Developer")
            Card {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    SwitchRow("Pro (testing)", "Unlock Pro features without a purchase. Debug builds only.", settings.pro, onSetPro)
                }
            }
        }

        SectionLabel("Custom tunings")
        Card {
            for ((i, t) in settings.customTunings.withIndex()) {
                if (i > 0) HorizontalDivider(color = Surface2)
                Row(
                    Modifier.fillMaxWidth().clickable { onEditTuning(t) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, fontSize = 16.sp, color = TextHi)
                        Text(
                            "${t.instrument.label} · " + t.strings.joinToString(" ") { it.name(t.flats) },
                            fontSize = 13.sp,
                            color = TextLo,
                        )
                    }
                    Text("Edit", fontSize = 13.sp, color = TextLo)
                }
            }
            if (settings.customTunings.isNotEmpty()) HorizontalDivider(color = Surface2)
            Box(
                Modifier.fillMaxWidth().clickable { onEditTuning(null) }.padding(16.dp),
            ) {
                Text("+  New tuning", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = TextHi)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
