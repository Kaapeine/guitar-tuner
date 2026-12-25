package com.vathsa.tuner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.StemService
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.StemModel
import com.vathsa.tuner.dsp.Stem
import kotlin.math.max
import kotlinx.coroutines.flow.StateFlow

/** The separated parts, each with a delete button, and separating (more of) them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StemsSheet(
    player: PracticeViewModel.Player,
    separating: StemService.State?,
    error: String?,
    onSeparate: (Set<Stem>) -> Unit,
    onStop: () -> Unit,
    onDiscard: () -> Unit,
    onDelete: (Set<Stem>) -> Unit,
) {
    var deleting by remember { mutableStateOf<Set<Stem>?>(null) }
    val working = separating?.songId == player.song.id
    var picking by remember(player.song.id, player.stems.isEmpty()) { mutableStateOf(player.stems.isEmpty()) }
    val missing = Stem.entries.filter { it !in player.stems }
    var wanted by remember(player.song.id, player.stems.keys) {
        mutableStateOf(if (player.stems.isEmpty()) setOf(Stem.Guitar, Stem.Vocals) else emptySet())
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SheetTitle(
            "Stems",
            if (player.stems.isEmpty()) "Split the song into parts, each with its own fader."
            else "Tap a part's name in the mixer to mute it.",
        )
        if (player.stems.isNotEmpty()) {
            val mb = max(1, player.frames * 4 / 1_000_000)
            Column(Modifier.padding(top = 8.dp, bottom = 12.dp).fillMaxWidth().bordered(CardShape)) {
                for (stem in player.stems.keys) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stem.name, color = TextHi, fontSize = 15.sp)
                        Text("$mb MB", color = TextLo, fontSize = 12.sp, modifier = Modifier.padding(start = 12.dp).weight(1f))
                        TextButton(
                            onClick = { deleting = setOf(stem) },
                            enabled = !working && !player.recording,
                            modifier = Modifier.semantics { contentDescription = "Delete ${stem.name}" },
                        ) { Text("Delete", color = TextLo, fontSize = 13.sp) }
                    }
                    HorizontalDivider(color = Line)
                }
                if (missing.isNotEmpty()) {
                    val canAdd = separating == null && player.unfinished == null && !player.recording
                    Text(
                        if (picking && canAdd) "Cancel" else "+  Add stem",
                        color = if (canAdd) TextHi else TextLo.copy(alpha = 0.4f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth().clickable(enabled = canAdd) { picking = !picking }.padding(16.dp),
                    )
                }
            }
        }
            val unfinished = player.unfinished
            when {
                working -> {
                    Text(separating.text, color = TextHi, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "You can leave the app or lock the phone while it works.",
                        color = TextLo,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                    )
                    PillButton("Stop", enabled = !separating.stopping, onClick = onStop)
                }
                separating != null -> Text(
                    "Busy separating \"${separating.title}\".",
                    color = TextLo,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                unfinished != null -> {
                    Text(
                        "Stopped at ${unfinished.done * 100 / unfinished.total.coerceAtLeast(1)}%: " +
                            unfinished.stems.joinToString(", ") { it.name.lowercase() },
                        color = TextHi,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Continue", primary = true, enabled = !player.recording) { onSeparate(unfinished.stems.toSet()) }
                        PillButton("Discard", onClick = onDiscard)
                    }
                }
                picking && missing.isNotEmpty() -> {
                    Text(
                        if (player.stems.isEmpty()) {
                            "Pick the parts you want to turn up, down or off. The rest of the song stays together as one part."
                        } else {
                            "Pick more parts. The whole song is separated again."
                        },
                        color = TextLo,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    FlowRow {
                        for (s in missing) {
                            val toggle = { wanted = if (s in wanted) wanted - s else wanted + s }
                            Row(
                                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = toggle).padding(end = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                androidx.compose.material3.Checkbox(
                                    checked = s in wanted,
                                    onCheckedChange = { toggle() },
                                    colors = androidx.compose.material3.CheckboxDefaults.colors(
                                        checkedColor = Blue,
                                        checkmarkColor = TextHi,
                                        uncheckedColor = TextLo,
                                    ),
                                )
                                Text(s.name, color = TextHi, fontSize = 13.sp)
                            }
                        }
                    }
                    val mb = player.frames * 4 * wanted.size / 1_000_000
                    Text(
                        "Takes a few minutes and ${max(1, mb)} MB of storage. " +
                            "The first time, it also downloads an ${StemModel.SIZE_MB} MB model.",
                        color = TextLo,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    PillButton("Separate", primary = true, enabled = wanted.isNotEmpty() && !player.recording) { onSeparate(wanted) }
                }
            }
            error?.let { Text(it, color = TextHi, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
            if (player.stems.size > 1 && !working) {
                TextButton(onClick = { deleting = player.stems.keys }, enabled = !player.recording) { Text("Delete all stems", color = TextLo) }
            }
    }
    deleting?.let { stems ->
        val one = stems.singleOrNull()
        ConfirmDialog(
            title = if (one != null) "Delete ${one.name}?" else "Delete all of this song's stems?",
            text = if (one != null) "Its sound goes back into the rest of the song. Getting it back means separating the song again."
            else "The song stays. Getting them back means separating it again.",
            confirm = "Delete",
            onConfirm = { onDelete(stems); deleting = null },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
fun KeySheet(transpose: Int, onTranspose: (Int) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SheetTitle("Key", "Move the whole song up or down. The speed stays the same.")
        Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            StepButton("−", enabled = transpose > -PracticeViewModel.MAX_TRANSPOSE) { onTranspose(transpose - 1) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(signed(transpose), fontSize = 48.sp, fontWeight = FontWeight.Bold, color = TextHi)
                Text(
                    if (transpose == 0) "original key" else if (transpose in -1..1) "semitone" else "semitones",
                    fontSize = 12.sp,
                    color = TextLo,
                )
            }
            StepButton("+", enabled = transpose < PracticeViewModel.MAX_TRANSPOSE) { onTranspose(transpose + 1) }
        }
        TextButton(onClick = { onTranspose(0) }, enabled = transpose != 0, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Reset", color = if (transpose != 0) TextHi else TextLo.copy(alpha = 0.4f))
        }
    }
}

@Composable
fun TakeSheet(player: PracticeViewModel.Player, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val take = player.take
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SheetTitle(
            "Your take",
            if (take == null) "Press record and play or sing along. Your take is lined up with the song, so you can play them back together."
            else "A new recording replaces it.",
        )
        if (take != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${time(take.frames)} from ${time(take.start.coerceAtLeast(0))}",
                    color = TextHi,
                    fontSize = 16.sp,
                    modifier = Modifier.weight(1f),
                )
                PillButton(if (confirm) "Really delete?" else "Delete", primary = confirm, enabled = !player.recording) {
                    if (confirm) onDelete() else confirm = true
                }
            }
        }
    }
}

/** The round trip takes are lined up with, and (debug builds) the engine. */
@Composable
fun SetupSheet(
    player: PracticeViewModel.Player,
    micGranted: Boolean,
    diagnostics: StateFlow<PracticeViewModel.Diagnostics>?,
    onMeasure: () -> Unit,
    onPreset: (NativeEngine.InputPreset) -> Unit,
    onBufferBursts: (Int) -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        SheetTitle("Timing", "Lines your recordings up with the song.")
        val t = player.timing
        Text(
            when {
                !micGranted -> "Recording and measuring need the microphone."
                t == null -> "Waiting for audio…"
                t.calibrated -> "Measured: %.1f ms on %s".format(t.ms, t.route)
                else -> "Estimated: %.1f ms on %s (not measured)".format(t.ms, t.route)
            },
            color = TextHi,
            fontSize = 13.sp,
        )
        Text(
            "Recordings are shifted back by this round trip so they line up with the song. " +
                "Measure once per output (speaker, each pair of headphones): it plays three chirps. " +
                "For headphones, hold an earcup to the phone's mic.",
            color = TextLo,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
        )
        PillButton(
            if (!micGranted) "Allow microphone" else if (player.measuring) "Listening…" else "Measure",
            enabled = !micGranted || (!player.measuring && !player.recording && t != null),
            onClick = onMeasure,
        )
        player.message?.let { Text(it, color = TextHi, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp)) }
        if (diagnostics != null) {
            EngineSection(diagnostics, enabled = !player.recording && !player.measuring, onPreset, onBufferBursts)
        }
    }
}
