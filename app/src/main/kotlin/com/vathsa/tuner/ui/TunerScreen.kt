package com.vathsa.tuner.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.ListenState
import com.vathsa.tuner.TunerUiState
import com.vathsa.tuner.dsp.Note
import com.vathsa.tuner.dsp.NoteReading
import com.vathsa.tuner.dsp.TunerEngine
import com.vathsa.tuner.dsp.Tuning
import com.vathsa.tuner.dsp.Tunings
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private val BUTTON_WIDTH = 210.dp
private val MENU_WIDTH = 300.dp

/** Enter "in tune" within ±5 ¢, leave only past ±7 ¢ so it doesn't flicker. */
private const val LOCK_ENTER_CENTS = TUNE_GREEN_CENTS
private const val LOCK_EXIT_CENTS = 7.0
/** How long you must hold in tune before it locks (green arc + haptic). */
private const val LOCK_HOLD_MS = 250L

@Composable
fun TunerScreen(
    state: TunerUiState,
    tunings: List<Tuning>,
    onSelectTuning: (Tuning?) -> Unit,
    /** Tune only this string; null picks the nearest. */
    onTarget: (Int?) -> Unit,
    /** Opens the tuner's settings. */
    onShowSettings: () -> Unit,
    onRequestPermission: () -> Unit,
    permanentlyDenied: Boolean,
    onOpenSettings: () -> Unit,
) {
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
    Column(
        // Below the top bar (back and gear).
        Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = TopBarHeight + 4.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TuningHeader(state.tuning, tunings, onSelectTuning, state.target, onTarget, activeNote = (state.provisional ?: state.reading)?.note)
        Spacer(Modifier.weight(1f))
        when (val l = state.listen) {
            ListenState.NoPermission -> PermissionPrompt(permanentlyDenied, onRequestPermission, onOpenSettings)
            is ListenState.Failed -> Message("Microphone error", l.message)
            is ListenState.Listening ->
                TunerDisplay(state.reading, state.provisional, l.update, flats = state.tuning?.flats == true)
        }
        Spacer(Modifier.weight(1f))
    }
        SettingsGear(onShowSettings)
    }
}

/**
 * Tuning name as a dropdown, with that tuning's string notes underneath.
 * The string currently being played is shown brighter. Tapping one tunes only that string.
 */
@Composable
private fun TuningHeader(
    selected: Tuning?,
    tunings: List<Tuning>,
    onSelect: (Tuning?) -> Unit,
    target: Int?,
    onTarget: (Int?) -> Unit,
    activeNote: Note?,
) {
    var open by remember { mutableStateOf(false) }
    // The room under the button. A taller menu would be moved up, over the button; this one scrolls.
    var bottom by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val bars = WindowInsets.systemBars.run { getTop(density) + getBottom(density) }
    val room = with(density) { (LocalWindowInfo.current.containerSize.height - bars - bottom).toDp() } - MENU_GAP - MENU_MARGIN
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.onGloballyPositioned { bottom = it.boundsInWindow().bottom }) {
            // Fixed size so it doesn't resize with the tuning name ("DADGAD" vs "Eb Standard").
            OutlineButton(
                onClick = { open = true },
                modifier = Modifier.size(width = BUTTON_WIDTH, height = 48.dp),
                shape = PillShape,
            ) {
                Text(
                    selected?.name ?: "Chromatic",
                    color = TextHi,
                    style = LocalTextStyle.current.copy(
                        fontSize = 16.sp,
                        lineHeight = 18.sp,
                        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                    ),
                    modifier = Modifier.align(Alignment.Center),
                )
                Chevron(Modifier.align(Alignment.CenterEnd).padding(end = 16.dp))
            }
            DropdownMenu(
                expanded = open,
                onDismissRequest = { open = false },
                containerColor = Bg,
                shape = MenuShape,
                border = BorderStroke(1.dp, BlueDark),
                // The menu anchors to the button's left edge; with a fixed width we can shift
                // it left by half the difference so it's centred under the (centred) button.
                modifier = Modifier.width(MENU_WIDTH).heightIn(max = room.coerceAtLeast(160.dp)),
                offset = DpOffset((BUTTON_WIDTH - MENU_WIDTH) / 2, MENU_GAP),
            ) {
                val options: List<Tuning?> = listOf(null) + tunings
                for ((i, t) in options.withIndex()) {
                    // A small heading wherever the group changes (Bass, Ukulele, Custom).
                    val prev = options.getOrNull(i - 1)
                    if (t != null && prev != null && menuGroup(prev) != menuGroup(t)) {
                        Text(
                            menuGroup(t).uppercase(),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            color = TextLo,
                            modifier = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 4.dp),
                        )
                    }
                    val isSelected = t == selected
                    DropdownMenuItem(
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    t?.name ?: "Chromatic",
                                    fontSize = 15.sp,
                                    color = TextHi,
                                    modifier = Modifier.width(130.dp).wrapContentWidth(Alignment.Start).blueUnderline(isSelected),
                                )
                                Text(
                                    t?.let { tt -> tt.strings.joinToString(" ") { it.name(tt.flats) } } ?: "",
                                    fontSize = 12.sp,
                                    color = TextLo,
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

        Spacer(Modifier.height(16.dp))
        Row(Modifier.height(44.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            if (selected == null) {
                Text("Any note", fontSize = 15.sp, color = TextLo)
            } else {
                for ((i, n) in selected.strings.withIndex()) {
                    val chosen = i == target
                    val on = chosen || (target == null && n == activeNote)
                    Box(
                        Modifier.weight(1f, fill = false).size(44.dp).clip(CircleShape)
                            .background(if (chosen) Blue else Color.Transparent)
                            .selectable(chosen, role = Role.RadioButton) { onTarget(if (chosen) null else i) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            n.name(selected.flats),
                            fontSize = 15.sp,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            color = if (on) TextHi else TextLo,
                            modifier = Modifier.blueUnderline(on && !chosen),
                        )
                    }
                }
            }
        }
        // Kept, empty, in chromatic mode, so the rest doesn't move.
        Text(
            when {
                selected == null -> ""
                target == null -> "Tap a string to tune only that one"
                else -> "Tuning one string. Tap it again for auto"
            },
            fontSize = 12.sp,
            color = TextLo,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

private val MENU_GAP = 8.dp

/** Material keeps menus this far from the bottom of the window. */
private val MENU_MARGIN = 48.dp

/** Heading a tuning sits under in the menu: its instrument, or "Custom" for the user's own. */
private fun menuGroup(t: Tuning): String = if (t in Tunings.all) t.instrument.label else "Custom"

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
private fun TunerDisplay(reading: NoteReading?, provisional: NoteReading?, update: TunerEngine.Update?, flats: Boolean) {
    val held = update?.held == true
    // A provisional note (just plucked, not confirmed) shows its name dimmed, with no
    // cents, needle or lock until it confirms.
    val shown = provisional ?: reading
    val cents = if (provisional != null) null else reading?.cents

    // Lock = within ±LOCK_ENTER_CENTS for LOCK_HOLD_MS. The effect is keyed on the wider
    // ±LOCK_EXIT_CENTS zone, so brief flickers between 5 and 7 cents neither restart the
    // timer nor unlock; only going past 7 cents (or losing the note) does.
    var locked by remember { mutableStateOf(false) }
    val near = cents != null && abs(cents) <= LOCK_EXIT_CENTS
    val currentCents by rememberUpdatedState(cents)
    val view = LocalView.current
    LaunchedEffect(near, shown?.note) {
        if (!near) {
            locked = false
            return@LaunchedEffect
        }
        if (locked) return@LaunchedEffect
        snapshotFlow { currentCents?.let { abs(it) <= LOCK_ENTER_CENTS } == true }.first { it }
        delay(LOCK_HOLD_MS)
        locked = true
        view.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.KEYBOARD_TAP,
        )
    }

    // Red when far off → green when in tune. Keeps the last colour while there's no reading.
    var lastCents by remember { mutableStateOf(TUNE_RED_CENTS) }
    if (cents != null) lastCents = cents
    val noteColor by animateColorAsState(tuneColor(lastCents), tween(150), label = "noteColor")

    Column(
        Modifier.fillMaxWidth().alpha(if (held) 0.55f else 1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TunerArc(cents, locked, ballColor = noteColor)

        Spacer(Modifier.height(8.dp))
        val flat = cents != null && !locked && cents < 0
        val sharp = cents != null && !locked && cents > 0
        Row(verticalAlignment = Alignment.CenterVertically) {
            TuneArrow(pointsRight = true, lit = flat) // flat → tune up
            Spacer(Modifier.width(20.dp))
            // Fixed width: the arrows stay put whether the note is "E" or "F#".
            Box(Modifier.width(200.dp), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.Bottom) {
                // With no note, draw an invisible placeholder rather than "": empty text lays
                // out at a different height, which would shift the cents / "Pluck a string" line.
                val color = when {
                    provisional != null -> TextLo
                    reading != null -> noteColor
                    else -> Color.Transparent
                }
                Text(
                    shown?.note?.name(flats) ?: "E",
                    fontSize = 112.sp,
                    lineHeight = 112.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-2).sp,
                    color = color,
                )
                if (shown != null) {
                    Text(
                        shown.note.octave.toString(),
                        fontSize = 28.sp,
                        color = color.copy(alpha = 0.5f),
                        modifier = Modifier.padding(bottom = 29.dp, start = 4.dp),
                    )
                }
            }
            }
            Spacer(Modifier.width(20.dp))
            TuneArrow(pointsRight = false, lit = sharp) // sharp → tune down
        }
        Text(
            text = when {
                cents != null -> "%+d".format(cents.roundToInt()) + " cents"
                provisional != null -> "·  ·  ·" // listening; cents follow once confirmed
                else -> "Pluck a string"
            },
            fontSize = 16.sp,
            color = if (cents != null) noteColor else TextLo,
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
        PillButton(
            if (permanentlyDenied) "Open settings" else "Allow microphone",
            primary = true,
            onClick = if (permanentlyDenied) onOpenSettings else onRequest,
        )
    }
}

@Composable
private fun Message(title: String, body: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextHi)
        Spacer(Modifier.height(8.dp))
        Text(body, fontSize = 15.sp, color = TextLo, textAlign = TextAlign.Center)
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000, heightDp = 780)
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
            onTarget = {},
            onShowSettings = {},
            onRequestPermission = {},
            permanentlyDenied = false,
            onOpenSettings = {},
        )
    }
}
