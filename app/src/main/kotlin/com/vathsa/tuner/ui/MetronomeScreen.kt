package com.vathsa.tuner.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.dsp.MetronomeRenderer
import com.vathsa.tuner.dsp.tempoName
import com.vathsa.tuner.settings.MetronomeFace
import com.vathsa.tuner.settings.MetronomePrefs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Knob travel per BPM: a full turn is 90 BPM. */
private const val DEG_PER_BPM = 4f
/** The LED arc: 270° from bottom-left, clockwise, like a hi-fi volume knob. */
private const val ARC_START = 135f
private const val ARC_SWEEP = 270f
private const val ARC_LEDS = 45

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MetronomeScreen(
    prefs: MetronomePrefs,
    playing: Boolean,
    clock: MetronomeClock,
    onBpm: (Int) -> Unit,
    onBeatsPerBar: (Int) -> Unit,
    onCycleAccent: (Int) -> Unit,
    onTap: () -> Unit,
    onToggle: () -> Unit,
    onUpdate: ((MetronomePrefs) -> MetronomePrefs) -> Unit,
    onShowSettings: () -> Unit,
    /** Show the pendulum instead of the dial. */
    pendulum: PendulumState? = null,
    /** Pro unlocked: the pendulum face is available. */
    pro: Boolean = false,
    /** Switch face (Dial ↔ Pendulum). */
    onFace: (MetronomeFace) -> Unit = {},
    /** Pendulum let go: start from its release phase. */
    onRelease: () -> Unit = {},
    onStop: () -> Unit = {},
) {
    var sheet by remember { mutableStateOf<Practice?>(null) }
    var proSheet by remember { mutableStateOf(false) }
    val shownBpm = if (playing && prefs.trainerOn) clock.liveBpm ?: prefs.bpm.toDouble() else prefs.bpm.toDouble()

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
    TopCenterLabel(formatElapsed(clock.elapsed), if (playing) TextHi else TextLo)
    SettingsGear(onShowSettings)
    // Face toggle, beside the gear: shows the face you'd switch to.
    IconButton(
        onClick = {
            when {
                pendulum != null -> onFace(MetronomeFace.Dial)
                pro -> onFace(MetronomeFace.Pendulum)
                else -> proSheet = true
            }
        },
        modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 52.dp),
    ) {
        FaceIcon(showPendulum = pendulum == null, locked = pendulum == null && !pro)
    }
    Column(
        Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = TopBarHeight, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Same frame on both tabs: lamps a fixed gap below the top bar, the Trainer/Tap/Gap
        // row a fixed gap above the tab bar, so neither moves when switching. Only the
        // middle changes: the dial and transport keys, or the pendulum.
        Spacer(Modifier.height(8.dp))
        // Bar length lives with the beats it changes: − lamps +.
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        ) {
            NeuButton({ onBeatsPerBar(prefs.beatsPerBar - 1) }, Modifier.size(32.dp), enabled = prefs.beatsPerBar > 1) {
                MinusIcon(Modifier.size(12.dp))
            }
            // Hug the lamps; take the leftover width only when a long bar needs it.
            Box(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                BeatLeds(prefs.pattern, clock.lit, onCycleAccent)
            }
            NeuButton(
                { onBeatsPerBar(prefs.beatsPerBar + 1) }, Modifier.size(32.dp),
                enabled = prefs.beatsPerBar < MetronomeRenderer.MAX_BEATS_PER_BAR,
            ) {
                PlusIcon(Modifier.size(12.dp))
            }
        }
        Spacer(Modifier.height(12.dp))

        if (pendulum != null) {
            PendulumFace(
                state = pendulum,
                bpm = shownBpm,
                playing = playing,
                clock = clock,
                onBpm = onBpm,
                onRelease = onRelease,
                onStop = onStop,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(0.5f))
            TempoDial(
                bpm = shownBpm,
                target = prefs.trainer.targetBpm.takeIf { prefs.trainerOn },
                flash = { clock.flash },
                onBpm = onBpm,
                onPress = onToggle,
            )
            // Transport keys belong to the dial; the pendulum is flicked to start, tapped to stop.
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            ) {
                NeuButton({ onBpm(prefs.bpm - 1) }, Modifier.size(36.dp), enabled = prefs.bpm > MetronomeRenderer.MIN_BPM) {
                    MinusIcon(Modifier.size(12.dp))
                }
                NeuButton(
                    onToggle, Modifier.size(width = 112.dp, height = 56.dp),
                    shape = RoundedCornerShape(28.dp), latched = playing, elevation = 2f,
                ) {
                    PlayPauseGlyph(playing, TextHi, Modifier.size(18.dp))
                }
                NeuButton({ onBpm(prefs.bpm + 1) }, Modifier.size(36.dp), enabled = prefs.bpm < MetronomeRenderer.MAX_BPM) {
                    PlusIcon(Modifier.size(12.dp))
                }
            }
            Spacer(Modifier.weight(0.3f))
        }

        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        ) {
            ModeKey("Trainer", on = prefs.trainerOn) { sheet = Practice.Trainer }
            NeuButton(onTap, Modifier.size(width = 72.dp, height = 40.dp), shape = RoundedCornerShape(20.dp)) {
                Text("Tap", fontSize = 14.sp, color = TextHi)
            }
            ModeKey("Gap", on = prefs.gapOn) { sheet = Practice.Gap }
        }
        Spacer(Modifier.height(16.dp))
    }
    }

    if (proSheet) {
        ModalBottomSheet(onDismissRequest = { proSheet = false }, containerColor = Surface1) {
            ProSheetContent(
                "Pendulum",
                "A wind-up pendulum metronome: drag the weight along the tempo scale, flick it to start.",
            )
        }
    }

    sheet?.let { which ->
        ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = Surface1) {
            when (which) {
                Practice.Trainer -> TrainerSheet(prefs, onUpdate)
                Practice.Gap -> GapSheet(prefs, onUpdate)
            }
        }
    }
}

private enum class Practice { Trainer, Gap }

/**
 * A mode key like a synth's: the lamp shows whether the mode is on; tapping opens its
 * settings, where it's switched on or off. The lamp is pinned near the left end and the
 * label centred in the rest of the key, so "Gap" and "Trainer" both sit naturally.
 */
@Composable
private fun ModeKey(label: String, on: Boolean, onClick: () -> Unit) {
    NeuButton(onClick, Modifier.size(width = 104.dp, height = 40.dp), shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(if (on) Color.White else Color(0xFF333333)))
            Text(
                label,
                fontSize = 14.sp,
                color = if (on) TextHi else TextLo,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * Endless tempo knob in a recessed well. Turn it (anywhere on the dial) to change tempo,
 * [DEG_PER_BPM] degrees per BPM with a haptic tick each step; tap it to start or stop.
 * The LED arc around it shows where the tempo sits in the range and pulses on each beat.
 */
@Composable
private fun TempoDial(bpm: Double, target: Int?, flash: () -> Float, onBpm: (Int) -> Unit, onPress: () -> Unit) {
    val view = LocalView.current
    val currentBpm by rememberUpdatedState(bpm)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val size = min(maxWidth, 320.dp)
        Box(
            Modifier
                .size(size)
                .pressed(CircleShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val c = Offset(this.size.width / 2f, this.size.height / 2f)
                        fun angleOf(p: Offset) = Math.toDegrees(atan2((p.y - c.y).toDouble(), (p.x - c.x).toDouble())).toFloat()
                        var last = angleOf(down.position)
                        var accum = 0f
                        var turned = 0f
                        var moved = false
                        var bpmNow = currentBpm.toInt()
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                            if (!ch.pressed) break
                            if ((ch.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            // Near the centre the angle is unstable; only turn from a bit out.
                            if (hypot(ch.position.x - c.x, ch.position.y - c.y) < c.x * 0.15f) { last = angleOf(ch.position); continue }
                            val a = angleOf(ch.position)
                            var d = a - last
                            if (d > 180) d -= 360
                            if (d < -180) d += 360
                            last = a
                            if (!moved) continue
                            ch.consume()
                            accum += d
                            turned += d
                            val steps = (accum / DEG_PER_BPM).toInt()
                            if (steps != 0) {
                                accum -= steps * DEG_PER_BPM
                                val next = (bpmNow + steps).coerceIn(MetronomeRenderer.MIN_BPM.toInt(), MetronomeRenderer.MAX_BPM.toInt())
                                if (next != bpmNow) {
                                    bpmNow = next
                                    onBpm(next)
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }
                        }
                        if (!moved) onPress()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // LED arc.
            Canvas(Modifier.fillMaxSize()) {
                val r = this.size.minDimension / 2
                val fraction = ((bpm - MetronomeRenderer.MIN_BPM) / (MetronomeRenderer.MAX_BPM - MetronomeRenderer.MIN_BPM)).toFloat()
                val f = flash()
                val lit = lerp(Color(0xFFBDBDBD), Color.White, f)
                for (i in 0 until ARC_LEDS) {
                    val t = i / (ARC_LEDS - 1f)
                    val rad = Math.toRadians((ARC_START + ARC_SWEEP * t).toDouble())
                    val dir = Offset(cos(rad).toFloat(), sin(rad).toFloat())
                    val on = t <= fraction + 1e-4f
                    val a = center + dir * (r * 0.86f)
                    val b = center + dir * (r * 0.93f)
                    if (on && f > 0.02f) drawLine(Color.White.copy(alpha = 0.12f * f), a, b, strokeWidth = 7.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(if (on) lit else Color(0xFF2C2C2C), a, b, strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            // The knob: raised, with a knurled rim and an indicator that turn with the tempo.
            val knob = size * 0.68f
            Box(Modifier.size(knob).raised(CircleShape, elevation = 1.5f))
            Canvas(
                Modifier.size(knob).graphicsLayer { rotationZ = ((currentBpm - MetronomeRenderer.MIN_BPM) * DEG_PER_BPM).toFloat() },
            ) {
                val r = this.size.minDimension / 2
                for (i in 0 until 90) {
                    val rad = Math.toRadians(i * 4.0)
                    val dir = Offset(cos(rad).toFloat(), sin(rad).toFloat())
                    drawLine(Color.Black.copy(alpha = 0.35f), center + dir * (r * 0.90f), center + dir * (r * 0.97f), 1.2.dp.toPx())
                }
                // Indicator dimple at 12 o'clock.
                val dot = Offset(center.x, center.y - r * 0.78f)
                drawCircle(TextHi, radius = 3.5.dp.toPx(), center = dot)
            }
            // The number sits exactly at the dial's centre; "bpm" above and the tempo name
            // below balance it, each half a line away.
            Text(
                "${bpm.toInt()}",
                fontSize = 64.sp,
                lineHeight = 64.sp,
                fontWeight = FontWeight.Bold,
                color = TextHi,
                style = LocalTextStyle.current.copy(
                    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                ),
            )
            Text(
                if (target != null) "bpm → $target" else "bpm",
                fontSize = 13.sp,
                color = TextLo,
                modifier = Modifier.offset(y = (-50).dp),
            )
            Text(
                tempoName(bpm),
                fontSize = 16.sp,
                fontStyle = FontStyle.Italic,
                color = TextLo,
                modifier = Modifier.offset(y = 50.dp),
            )
        }
    }
}

@Composable
private fun TrainerSheet(prefs: MetronomePrefs, onUpdate: ((MetronomePrefs) -> MetronomePrefs) -> Unit) {
    val t = prefs.trainer
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SheetTitle("Speed trainer", "Raise (or lower) the tempo every few bars until it reaches the target.")
        SwitchRow("On", null, prefs.trainerOn) { on -> onUpdate { it.copy(trainerOn = on) } }
        Stepper("Change by", "${t.stepBpm} BPM", t.stepBpm > 1, t.stepBpm < 20) { d ->
            onUpdate { it.copy(trainer = t.copy(stepBpm = t.stepBpm + d)) }
        }
        Stepper("Every", bars(t.everyBars), t.everyBars > 1, t.everyBars < 16) { d ->
            onUpdate { it.copy(trainer = t.copy(everyBars = t.everyBars + d)) }
        }
        Stepper(
            "Target", "${t.targetBpm} BPM",
            t.targetBpm > MetronomeRenderer.MIN_BPM, t.targetBpm < MetronomeRenderer.MAX_BPM, step = 5,
        ) { d ->
            val v = (t.targetBpm + d).coerceIn(MetronomeRenderer.MIN_BPM.toInt(), MetronomeRenderer.MAX_BPM.toInt())
            onUpdate { it.copy(trainer = t.copy(targetBpm = v)) }
        }
    }
}

@Composable
private fun GapSheet(prefs: MetronomePrefs, onUpdate: ((MetronomePrefs) -> MetronomePrefs) -> Unit) {
    val g = prefs.gapBars
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SheetTitle(
            "Gap bars",
            "Click for a few bars, then go silent: keep time on your own, and see if you're still on the beat when it comes back.",
        )
        SwitchRow("On", null, prefs.gapOn) { on -> onUpdate { it.copy(gapOn = on) } }
        Stepper("Play", bars(g.playBars), g.playBars > 1, g.playBars < 16) { d ->
            onUpdate { it.copy(gapBars = g.copy(playBars = g.playBars + d)) }
        }
        Stepper("Silent", bars(g.muteBars), g.muteBars > 1, g.muteBars < 16) { d ->
            onUpdate { it.copy(gapBars = g.copy(muteBars = g.muteBars + d)) }
        }
    }
}

@Composable
private fun SheetTitle(title: String, description: String) {
    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextHi)
    Text(description, fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
}

private fun bars(n: Int) = if (n == 1) "1 bar" else "$n bars"

/** A label with −/+ around a value; calls [onStep] with −[step] or +[step]. */
@Composable
fun Stepper(label: String, value: String, canDown: Boolean, canUp: Boolean, step: Int = 1, onStep: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp, color = TextLo, modifier = Modifier.weight(1f))
        StepButton("−", enabled = canDown) { onStep(-step) }
        Text(value, fontSize = 15.sp, color = TextHi, textAlign = TextAlign.Center, modifier = Modifier.width(96.dp))
        StepButton("+", enabled = canUp) { onStep(step) }
    }
}
