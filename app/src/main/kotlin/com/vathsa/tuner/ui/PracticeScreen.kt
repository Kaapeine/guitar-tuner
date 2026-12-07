package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.StemService
import com.vathsa.tuner.audio.StemModel
import com.vathsa.tuner.audio.StemSeparator
import com.vathsa.tuner.dsp.Stem
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.SongLibrary
import kotlin.math.max
import kotlin.math.roundToInt

/** m:ss for a frame count at the engine rate. */
private fun time(frames: Long): String {
    val s = (frames / NativeEngine.SAMPLE_RATE).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun PracticeLibraryScreen(
    songs: List<SongLibrary.Song>,
    import: PracticeViewModel.Import,
    micGranted: Boolean,
    onRequestPermission: () -> Unit,
    onAdd: () -> Unit,
    onCancelImport: () -> Unit,
    onDismissError: () -> Unit,
    onOpen: (SongLibrary.Song) -> Unit,
    onDelete: (SongLibrary.Song) -> Unit,
) {
    var confirmDelete by remember { mutableStateOf<SongLibrary.Song?>(null) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp).padding(top = TopBarHeight)) {
        if (!micGranted) {
            Text(
                "Practice uses the microphone (for recording and hearing yourself), so it needs access.",
                color = TextLo,
                fontSize = 14.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            PillButton("Allow microphone", primary = true, onClick = onRequestPermission)
            Spacer(Modifier.height(16.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val busy = import.progress != null
            PillButton("Add song", primary = !busy, enabled = !busy, onClick = onAdd)
            if (busy) {
                Text(
                    "Importing… ${((import.progress ?: 0f) * 100).roundToInt()}%",
                    color = TextHi,
                    modifier = Modifier.padding(horizontal = 16.dp).weight(1f),
                )
                TextButton(onClick = onCancelImport) { Text("Cancel", color = TextLo) }
            }
        }
        import.error?.let { err ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text(err, color = TextHi, fontSize = 14.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismissError) { Text("OK", color = TextLo) }
            }
        }
        SectionLabel("Songs")
        if (songs.isEmpty()) {
            Text("Add an MP3 (or any audio file) to practise along with it.", color = TextLo, fontSize = 14.sp)
        } else {
            LazyColumn(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1)) {
                items(songs, key = { it.id }) { song ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(song) }.padding(start = 16.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(song.title, color = TextHi, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(song.artist, time(song.frames)).joinToString(" · "),
                                color = TextLo,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { confirmDelete = song }) { Text("Delete", color = TextLo) }
                    }
                    if (song != songs.last()) HorizontalDivider(color = Surface2, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
    confirmDelete?.let { song ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = Surface1,
            title = { Text("Delete \"${song.title}\"?", color = TextHi) },
            text = { Text("It's removed from the app. The original file on your phone isn't touched.", color = TextLo) },
            confirmButton = {
                TextButton(onClick = { onDelete(song); confirmDelete = null }) { Text("Delete", color = TextHi) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel", color = TextLo) } },
        )
    }
}

@Composable
fun PracticePlayerScreen(
    player: PracticeViewModel.Player,
    separating: StemService.State?,
    separateError: String?,
    onSeparate: (Set<Stem>) -> Unit,
    onStopSeparating: () -> Unit,
    onDiscardUnfinished: () -> Unit,
    onDeleteStems: () -> Unit,
    onPart: (Stem?, PracticeViewModel.Part) -> Unit,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Int) -> Unit,
    onLoopA: () -> Unit,
    onLoopB: () -> Unit,
    onToggleLoop: () -> Unit,
    onClearLoop: () -> Unit,
    onTranspose: (Int) -> Unit,
    onRecord: () -> Unit,
    onDeleteTake: () -> Unit,
    onHearTake: (Boolean) -> Unit,
    onTakeDb: (Float) -> Unit,
    onSongDb: (Float) -> Unit,
    onMonitor: (Boolean) -> Unit,
    onMonitorDb: (Float) -> Unit,
    onMeasure: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    var confirmDeleteTake by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader(player.song.title, onBack)
        player.song.artist?.let { Text(it, color = TextLo, fontSize = 14.sp, modifier = Modifier.padding(start = 48.dp)) }
        Spacer(Modifier.height(24.dp))

        Waveform(player, onSeek, Modifier.fillMaxWidth().height(120.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text(time(player.position), color = TextHi, fontSize = 14.sp)
            Spacer(Modifier.weight(1f))
            Text(time(player.frames), color = TextLo, fontSize = 14.sp)
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PillButton("−5 s", enabled = player.loaded && !player.recording) { onSkip(-5) }
            PillButton(if (player.playing) "Pause" else "Play", primary = true, enabled = player.loaded, onClick = onTogglePlay)
            PillButton("+5 s", enabled = player.loaded && !player.recording) { onSkip(5) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.Center) {
            PillButton(
                if (player.recording) "● Stop recording  ${time(player.recorded)}" else "● Record",
                primary = player.recording,
                enabled = player.loaded && !player.measuring,
                onClick = onRecord,
            )
        }
        if (!player.loaded) Text("Loading…", color = TextLo, fontSize = 14.sp)
        player.message?.let { msg ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(msg, color = TextHi, fontSize = 14.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismissMessage) { Text("OK", color = TextLo) }
            }
        }

        if (StemSeparator.supported) {
            SectionLabel("Stems")
            StemsCard(player, separating, separateError, onSeparate, onStopSeparating, onDiscardUnfinished, onDeleteStems, onPart)
        }

        SectionLabel("Your take")
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                val take = player.take
                if (take == null) {
                    Text(
                        "Press Record and play or sing along. Your take is lined up with the song, so you can play it back together.",
                        color = TextLo,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${time(take.frames)} from ${time(take.start.coerceAtLeast(0))}",
                            color = TextHi,
                            fontSize = 16.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { confirmDeleteTake = true }, enabled = !player.recording) {
                            Text("Delete", color = TextLo)
                        }
                    }
                    SwitchRow("Play my take", null, player.hearTake, onHearTake)
                    DbSlider("Take", player.takeDb, onTakeDb)
                }
                DbSlider("Song", player.songDb, onSongDb)
            }
        }

        SectionLabel("Hear yourself")
        Card {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SwitchRow(
                    "Monitor the mic",
                    if (player.monitorBlocked) "Plug in wired or USB headphones: through the speaker it would feed back"
                    else "Wired or USB headphones. Bluetooth adds too much delay",
                    player.monitor,
                    onMonitor,
                )
                DbSlider("Level", player.monitorDb, onMonitorDb)
            }
        }

        SectionLabel("Loop")
        Card {
            Column(Modifier.padding(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(player.loopA?.let { "A ${time(it)}" } ?: "Set A", enabled = player.loaded, onClick = onLoopA)
                    PillButton(player.loopB?.let { "B ${time(it)}" } ?: "Set B", enabled = player.loaded, onClick = onLoopB)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(
                        if (player.loopOn) "Looping" else "Loop off",
                        primary = player.loopOn,
                        enabled = player.loopReady,
                        onClick = onToggleLoop,
                    )
                    PillButton("Clear", enabled = player.loopA != null || player.loopB != null, onClick = onClearLoop)
                }
                Text(
                    "Tap A and B while it plays to mark a section. It repeats until you turn the loop off.",
                    color = TextLo,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        }

        SectionLabel("Transpose")
        Card {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                StepButton("−", enabled = player.transpose > -PracticeViewModel.MAX_TRANSPOSE) { onTranspose(player.transpose - 1) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when {
                            player.transpose == 0 -> "Original key"
                            player.transpose > 0 -> "+${player.transpose} semitone${if (player.transpose == 1) "" else "s"}"
                            else -> "${player.transpose} semitone${if (player.transpose == -1) "" else "s"}"
                        },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextHi,
                    )
                    if (player.transpose != 0) {
                        TextButton(onClick = { onTranspose(0) }) { Text("Reset", color = TextLo) }
                    }
                }
                StepButton("+", enabled = player.transpose < PracticeViewModel.MAX_TRANSPOSE) { onTranspose(player.transpose + 1) }
            }
        }
        SectionLabel("Timing")
        Card {
            Column(Modifier.padding(16.dp)) {
                val t = player.timing
                Text(
                    when {
                        t == null -> "Waiting for audio…"
                        t.calibrated -> "Measured: %.1f ms on %s".format(t.ms, t.route)
                        else -> "Estimated: %.1f ms on %s (not measured)".format(t.ms, t.route)
                    },
                    color = TextHi,
                    fontSize = 14.sp,
                )
                Text(
                    "Recordings are shifted back by this round trip so they line up with the song. " +
                        "Measure once per output (speaker, each pair of headphones): it plays three chirps. " +
                        "For headphones, hold an earcup to the phone's mic.",
                    color = TextLo,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
                )
                PillButton(
                    if (player.measuring) "Listening…" else "Measure",
                    enabled = !player.measuring && !player.recording && t != null,
                    onClick = onMeasure,
                )
            }
        }
        Spacer(Modifier.height(32.dp))
    }
    if (confirmDeleteTake) {
        AlertDialog(
            onDismissRequest = { confirmDeleteTake = false },
            containerColor = Surface1,
            title = { Text("Delete your take?", color = TextHi) },
            confirmButton = {
                TextButton(onClick = { onDeleteTake(); confirmDeleteTake = false }) { Text("Delete", color = TextHi) }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteTake = false }) { Text("Cancel", color = TextLo) } },
        )
    }
}

/** The mix of the separated parts, and separating (more of) them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StemsCard(
    player: PracticeViewModel.Player,
    separating: StemService.State?,
    error: String?,
    onSeparate: (Set<Stem>) -> Unit,
    onStop: () -> Unit,
    onDiscard: () -> Unit,
    onDelete: () -> Unit,
    onPart: (Stem?, PracticeViewModel.Part) -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var picking by remember(player.song.id, player.stems.isEmpty()) { mutableStateOf(player.stems.isEmpty()) }
    val missing = Stem.entries.filter { it !in player.stems }
    var wanted by remember(player.song.id, player.stems.keys) {
        mutableStateOf(if (player.stems.isEmpty()) setOf(Stem.Guitar, Stem.Vocals) else emptySet())
    }
    Card {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            for ((stem, part) in player.stems) PartRow(stem.name, part) { onPart(stem, it) }
            if (player.stems.isNotEmpty()) PartRow("Everything else", player.rest) { onPart(null, it) }

            val unfinished = player.unfinished
            when {
                separating?.songId == player.song.id -> {
                    Text(separating.text, color = TextHi, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "You can leave the app or lock the phone while it works.",
                        color = TextLo,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                    )
                    PillButton("Stop", enabled = !separating.stopping, onClick = onStop)
                }
                separating != null -> Text(
                    "Busy separating \"${separating.title}\".",
                    color = TextLo,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                unfinished != null -> {
                    Text(
                        "Stopped at ${unfinished.done * 100 / unfinished.total.coerceAtLeast(1)}%: " +
                            unfinished.stems.joinToString(", ") { it.name.lowercase() },
                        color = TextHi,
                        fontSize = 16.sp,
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
                        fontSize = 13.sp,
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
                                        checkedColor = TextHi,
                                        checkmarkColor = Bg,
                                        uncheckedColor = TextLo,
                                    ),
                                )
                                Text(s.name, color = TextHi, fontSize = 14.sp)
                            }
                        }
                    }
                    val mb = player.frames * 4 * wanted.size / 1_000_000
                    Text(
                        "Takes a few minutes and ${max(1, mb)} MB of storage. " +
                            "The first time, it also downloads an ${StemModel.SIZE_MB} MB model.",
                        color = TextLo,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    PillButton("Separate", primary = true, enabled = wanted.isNotEmpty() && !player.recording) { onSeparate(wanted) }
                }
            }
            error?.let { Text(it, color = TextHi, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
            if (player.stems.isNotEmpty() && separating?.songId != player.song.id) {
                Row {
                    if (missing.isNotEmpty() && separating == null && unfinished == null) {
                        TextButton(onClick = { picking = !picking }) { Text(if (picking) "Not now" else "Add parts", color = TextLo) }
                    }
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete stems", color = TextLo) }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Surface1,
            title = { Text("Delete this song's stems?", color = TextHi) },
            text = { Text("The song stays. Getting them back means separating it again.", color = TextLo) },
            confirmButton = { TextButton(onClick = { onDelete(); confirmDelete = false }) { Text("Delete", color = TextHi) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = TextLo) } },
        )
    }
}

@Composable
private fun PartRow(name: String, part: PracticeViewModel.Part, onChange: (PracticeViewModel.Part) -> Unit) {
    SwitchRow(name, null, part.on) { onChange(part.copy(on = it)) }
    if (part.on) DbSlider("Level", part.db) { onChange(part.copy(db = it)) }
}

/** A labelled volume slider, −30 to +6 dB. */
@Composable
private fun DbSlider(label: String, db: Float, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        Text(label, fontSize = 14.sp, color = TextLo, modifier = Modifier.width(56.dp))
        androidx.compose.material3.Slider(
            value = db,
            onValueChange = onChange,
            valueRange = -30f..6f,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = TextHi,
                activeTrackColor = TextHi,
                inactiveTrackColor = Surface2,
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        Text("%+.0f dB".format(db), fontSize = 13.sp, color = TextHi, modifier = Modifier.width(52.dp))
    }
}

/**
 * The whole song as bars of peak level: played part bright, the rest dim, the loop shaded,
 * a line at what's being heard. Tap or drag to seek.
 */
@Composable
private fun Waveform(player: PracticeViewModel.Player, onSeek: (Long) -> Unit, modifier: Modifier) {
    val peaks = player.peaks
    val frames = player.frames
    val seek by rememberUpdatedState(onSeek)
    val toFrame = { x: Float, width: Int -> (x / width * frames).toLong().coerceIn(0, frames) }
    Canvas(
        modifier
            .pointerInput(frames) { detectTapGestures { seek(toFrame(it.x, size.width)) } }
            .pointerInput(frames) {
                detectHorizontalDragGestures { change, _ -> seek(toFrame(change.position.x, size.width)) }
            },
    ) {
        if (frames <= 0) return@Canvas
        val w = size.width
        val h = size.height
        fun xOf(f: Long) = (f.toFloat() / frames) * w

        val a = player.loopA
        val b = player.loopB
        if (a != null && b != null && b > a) {
            drawRect(
                if (player.loopOn) Surface2 else Surface1,
                topLeft = Offset(xOf(a), 0f),
                size = Size(xOf(b) - xOf(a), h),
            )
        }

        val bar = 2.dp.toPx()
        val gap = 1.dp.toPx()
        val n = max(1, (w / (bar + gap)).toInt())
        val playX = xOf(player.position)
        if (peaks.isNotEmpty()) {
            for (i in 0 until n) {
                val from = (i.toLong() * peaks.size / n).toInt()
                val to = max(from + 1, ((i + 1).toLong() * peaks.size / n).toInt()).coerceAtMost(peaks.size)
                var p = 0f
                for (k in from until to) p = max(p, peaks[k])
                val x = i * (bar + gap)
                val bh = max(bar, p * h)
                drawRect(
                    if (x + bar / 2 <= playX) TextHi else TextLo,
                    topLeft = Offset(x, (h - bh) / 2),
                    size = Size(bar, bh),
                )
            }
        }
        // The take, as a thin bar under the waveform.
        player.take?.let { t ->
            val x0 = xOf(t.start.coerceAtLeast(0))
            val x1 = xOf((t.start + t.frames).coerceAtMost(frames))
            drawRect(TextHi.copy(alpha = 0.5f), topLeft = Offset(x0, h - 3.dp.toPx()), size = Size(x1 - x0, 3.dp.toPx()))
        }
        if (a != null) drawLine(TextHi.copy(alpha = 0.6f), Offset(xOf(a), 0f), Offset(xOf(a), h), 1.dp.toPx())
        if (b != null) drawLine(TextHi.copy(alpha = 0.6f), Offset(xOf(b), 0f), Offset(xOf(b), h), 1.dp.toPx())
        drawLine(TextHi, Offset(playX, 0f), Offset(playX, h), 2.dp.toPx())
    }
}
