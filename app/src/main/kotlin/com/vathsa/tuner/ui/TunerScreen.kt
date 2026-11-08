package com.vathsa.tuner.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.ListenState
import com.vathsa.tuner.TunerUiState
import com.vathsa.tuner.dsp.Note
import com.vathsa.tuner.dsp.NoteReading
import com.vathsa.tuner.dsp.TunerEngine
import com.vathsa.tuner.dsp.Tuning
import com.vathsa.tuner.dsp.Tunings
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** Enter "in tune" within ±3 ¢, leave only past ±5 ¢ so it doesn't flicker. */
private const val LOCK_ENTER_CENTS = 3.0
private const val LOCK_EXIT_CENTS = 5.0
/** How long you must hold in tune before it locks (pulse + haptic). */
private const val LOCK_HOLD_MS = 500L

@Composable
fun TunerScreen(
    state: TunerUiState,
    tunings: List<Tuning>,
    onSelectTuning: (Tuning?) -> Unit,
    onRequestPermission: () -> Unit,
    permanentlyDenied: Boolean,
    onOpenSettings: () -> Unit,
    /** Debug builds only: tap to start/stop capturing raw audio. Null hides the button. */
    onRecord: (() -> Unit)? = null,
    recording: Boolean = false,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TuningHeader(state.tuning, tunings, onSelectTuning, activeNote = state.reading?.note)
        Spacer(Modifier.weight(1f))
        when (val l = state.listen) {
            ListenState.NoPermission -> PermissionPrompt(permanentlyDenied, onRequestPermission, onOpenSettings)
            is ListenState.Failed -> Message("Microphone error", l.message)
            is ListenState.Listening -> TunerDisplay(state.reading, l.update, flats = state.tuning?.flats == true)
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            LevelMeter((state.listen as? ListenState.Listening)?.update?.levelDb)
            if (onRecord != null) {
                Spacer(Modifier.width(16.dp))
                Text(
                    if (recording) "■ STOP" else "REC",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = if (recording) TextHi else TextLo,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(onClick = onRecord)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/**
 * Tuning name as a dropdown, with that tuning's string notes underneath.
 * The string currently being played is shown brighter.
 */
@Composable
private fun TuningHeader(
    selected: Tuning?,
    tunings: List<Tuning>,
    onSelect: (Tuning?) -> Unit,
    activeNote: Note?,
) {
    var open by remember { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            Row(
                Modifier
                    .inset(RoundedCornerShape(50))
                    .clickable { open = true }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    selected?.name ?: "Chromatic",
                    color = TextHi,
                    style = LocalTextStyle.current.copy(
                        fontSize = 18.sp,
                        lineHeight = 18.sp,
                        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                    ),
                )
                Spacer(Modifier.width(10.dp))
                // Heros has a tall ascent, so the letters sit ~0.1em below the line box's
                // center; nudge the chevron down to match the visual center of the text.
                Chevron(Modifier.offset(y = 2.dp))
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                containerColor = Surface1,
                shape = RoundedCornerShape(12.dp),
            ) {
                val options: List<Tuning?> = listOf(null) + tunings
                for (t in options) {
                    val isSelected = t == selected
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    t?.name ?: "Chromatic",
                                    fontSize = 16.sp,
                                    color = if (isSelected) TextHi else TextLo,
                                    modifier = Modifier.width(130.dp),
                                )
                                Text(
                                    t?.let { tt -> tt.strings.joinToString(" ") { it.name(tt.flats) } } ?: "",
                                    fontSize = 13.sp,
                                    color = TextLo.copy(alpha = 0.6f),
                                )
                            }
                        },
                        onClick = {
                            onSelect(t)
                            open = false
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (selected == null) {
                Text("Any note", fontSize = 16.sp, color = TextLo)
            } else {
                for (n in selected.strings) {
                    val on = n == activeNote
                    Text(
                        n.name(selected.flats),
                        fontSize = 16.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) TextHi else TextLo,
                    )
                }
            }
        }
    }
}

@Composable
private fun Chevron(modifier: Modifier = Modifier) {
    Canvas(modifier.size(10.dp)) {
        val w = size.width
        val h = size.height
        drawPath(
            // Vertically centered in its box: arms at 25%, point at 75%.
            Path().apply {
                moveTo(0f, h * 0.25f); lineTo(w / 2f, h * 0.75f); lineTo(w, h * 0.25f)
            },
            TextLo,
            style = Stroke(width = w * 0.16f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun TunerDisplay(reading: NoteReading?, update: TunerEngine.Update?, flats: Boolean) {
    val held = update?.held == true
    val cents = reading?.cents

    // Lock = held within tolerance for LOCK_HOLD_MS, with hysteresis on exit.
    var locked by remember { mutableStateOf(false) }
    val inZone = cents != null && !held && abs(cents) <= if (locked) LOCK_EXIT_CENTS else LOCK_ENTER_CENTS
    val view = LocalView.current
    LaunchedEffect(inZone) {
        if (inZone && !locked) {
            delay(LOCK_HOLD_MS)
            locked = true
            view.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
                else HapticFeedbackConstants.KEYBOARD_TAP,
            )
        } else if (!inZone && !held) {
            locked = false
        }
    }
    LaunchedEffect(reading?.note) { if (reading == null) locked = false }

    // Dim while off-pitch, full brightness when locked.
    val noteColor by animateColorAsState(if (locked || reading == null) TextHi else TextHi.copy(alpha = 0.85f), label = "noteColor")

    Column(
        Modifier.fillMaxWidth().alpha(if (held) 0.55f else 1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TunerArc(cents, locked)

        Spacer(Modifier.height(8.dp))
        val flat = reading != null && !locked && reading.cents < 0
        val sharp = reading != null && !locked && reading.cents > 0
        Row(verticalAlignment = Alignment.CenterVertically) {
            TuneArrow(pointsRight = true, lit = flat) // flat → tune up
            Spacer(Modifier.width(28.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    reading?.note?.name(flats) ?: "–",
                    fontSize = 112.sp,
                    lineHeight = 112.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-2).sp,
                    color = noteColor,
                )
                if (reading != null) {
                    Text(
                        reading.note.octave.toString(),
                        fontSize = 28.sp,
                        color = noteColor.copy(alpha = 0.5f),
                        modifier = Modifier.padding(bottom = 18.dp, start = 4.dp),
                    )
                }
            }
            Spacer(Modifier.width(28.dp))
            TuneArrow(pointsRight = false, lit = sharp) // sharp → tune down
        }
        Text(
            text = cents?.let { "%+d".format(it.roundToInt()) + " cents" } ?: "Pluck a string",
            fontSize = 18.sp,
            color = TextLo,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = when {
                reading == null -> " "
                locked -> "IN TUNE"
                reading.cents < 0 -> "TUNE UP"
                else -> "TUNE DOWN"
            },
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            color = if (locked) TextHi else TextLo,
        )
    }
}

/** Input level, −80..0 dBFS. Handy for calibrating the noise gate on a real device. */
@Composable
private fun LevelMeter(levelDb: Double?) {
    val fraction = (((levelDb ?: -80.0) + 80.0) / 80.0).coerceIn(0.0, 1.0).toFloat()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(120.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(Track)) {
            Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(TextLo))
        }
        Spacer(Modifier.width(10.dp))
        Text(
            levelDb?.let { "%.0f dB".format(it.coerceAtLeast(-99.0)) } ?: "",
            fontSize = 11.sp,

            color = TextLo,
        )
    }
}

@Composable
private fun PermissionPrompt(permanentlyDenied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Message(
            "Microphone needed",
            if (permanentlyDenied) "Microphone access is off. Turn it on in Settings → Permissions."
            else "The tuner listens to your guitar. Audio never leaves the phone.",
        )
        Spacer(Modifier.height(24.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Surface2)
                .clickable(onClick = if (permanentlyDenied) onOpenSettings else onRequest)
                .padding(horizontal = 28.dp, vertical = 14.dp),
        ) {
            Text(
                if (permanentlyDenied) "Open settings" else "Allow microphone",
                fontWeight = FontWeight.SemiBold,
                color = TextHi,
            )
        }
    }
}

@Composable
private fun Message(title: String, body: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextHi)
        Spacer(Modifier.height(8.dp))
        Text(body, fontSize = 16.sp, color = TextLo, textAlign = TextAlign.Center)
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0A0A0F, heightDp = 780)
@Composable
private fun TunerScreenPreview() {
    val f = 83.1 // low E, ~15 cents sharp
    TunerTheme {
        TunerScreen(
            state = TunerUiState(
                listen = ListenState.Listening(TunerEngine.Update(-28.0, f, 0.97, held = false)),
                tuning = Tunings.Standard,
                reading = Tunings.Standard.nearestString(f),
            ),
            tunings = Tunings.all,
            onSelectTuning = {},
            onRequestPermission = {},
            permanentlyDenied = false,
            onOpenSettings = {},
        )
    }
}
