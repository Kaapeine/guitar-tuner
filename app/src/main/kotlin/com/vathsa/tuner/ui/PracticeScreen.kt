package com.vathsa.tuner.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.StemService
import com.vathsa.tuner.audio.NativeEngine
import com.vathsa.tuner.audio.StemSeparator
import com.vathsa.tuner.dsp.Stem
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** m:ss for a frame count at the engine rate. */
internal fun time(frames: Long): String {
    val s = (frames / NativeEngine.SAMPLE_RATE).toInt()
    return "%d:%02d".format(s / 60, s % 60)
}

internal fun signed(n: Int) = if (n > 0) "+$n" else if (n < 0) "−${-n}" else "0"

private enum class Sheet { Stems, Take, Key, Setup }

/** Below this the controls can't all fit, so the screen scrolls instead. */
private val MIN_HEIGHT = 600.dp

/**
 * The player, top to bottom: the waveform, where loops are set, the transport, a mixer with a
 * fader for everything you can hear, then keys that open settings.
 */
@Composable
fun PracticePlayerScreen(
    player: PracticeViewModel.Player,
    inputDb: StateFlow<Float>,
    /** Engine settings and stream facts, at the bottom. Null hides them. */
    diagnostics: StateFlow<PracticeViewModel.Diagnostics>?,
    onPreset: (NativeEngine.InputPreset) -> Unit,
    onBufferBursts: (Int) -> Unit,
    /** Without it, recording, hearing yourself and measuring ask for it. */
    micGranted: Boolean,
    separating: StemService.State?,
    separateError: String?,
    onSeparate: (Set<Stem>) -> Unit,
    onStopSeparating: () -> Unit,
    onDiscardUnfinished: () -> Unit,
    onDeleteStems: (Set<Stem>) -> Unit,
    onPart: (Stem?, PracticeViewModel.Part) -> Unit,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Int) -> Unit,
    onLoop: (Long, Long) -> Unit,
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
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    // A loop being dragged, shown but not played until the finger lifts.
    var draft by remember(player.song.id) { mutableStateOf<LongRange?>(null) }
    val shown = draft?.let { player.copy(loopA = it.first, loopB = it.last) } ?: player
    val level = inputDb.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val short = maxHeight < MIN_HEIGHT
            Column(
                if (short) Modifier.verticalScroll(rememberScrollState()).height(MIN_HEIGHT) else Modifier.fillMaxSize(),
            ) {
                Header(player, onBack) { sheet = Sheet.Setup }
                Column(Modifier.weight(0.62f).fillMaxWidth().padding(top = 8.dp)) {
                    WaveformCloseUp(shown, onSeek, { draft = it }, onLoop, Modifier.weight(1f).fillMaxWidth())
                    WaveformOverview(
                        shown,
                        onSeek,
                        { draft = it },
                        onLoop,
                        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp).height(48.dp),
                    )
                }
                LoopLine(shown, onClearLoop)
                Time(player)
                Spacer(Modifier.height(8.dp))
                Transport(player, onRecord, onSkip, onTogglePlay, onToggleLoop)
                Spacer(Modifier.height(20.dp))
                Mixer(
                    strips(player, level, onPart, onSongDb, onTakeDb, onHearTake, onMonitor, onMonitorDb),
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                )
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                    if (StemSeparator.supported) {
                        val percent = separating?.takeIf { it.songId == player.song.id }?.progress?.let { "${(it * 100).roundToInt()}%" }
                        val label = if (percent != null) "Stems $percent" else if (separateError != null) "Stems !" else "Stems"
                        ModeKey(label, on = null) { sheet = Sheet.Stems }
                    }
                    ModeKey("Takes", on = null) { sheet = Sheet.Take }
                    ModeKey(if (player.transpose == 0) "Key" else "Key ${signed(player.transpose)}", on = player.transpose != 0) { sheet = Sheet.Key }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        // Why something stopped or couldn't start: goes away by itself, or with a tap.
        player.message?.let { msg ->
            LaunchedEffect(msg, sheet) {
                if (sheet != null) return@LaunchedEffect
                delay(6_000)
                onDismissMessage()
            }
            Box(
                Modifier.align(Alignment.TopCenter).padding(start = 20.dp, end = 20.dp, top = TopBarHeight + 8.dp)
                    .bordered(CardShape, Blue).clickable(onClick = onDismissMessage)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) { Text(msg, color = TextHi, fontSize = 13.sp) }
        }
    }

    sheet?.let { which ->
        PanelSheet({ sheet = null }) {
            when (which) {
                Sheet.Stems -> StemsSheet(player, separating, separateError, onSeparate, onStopSeparating, onDiscardUnfinished, onDeleteStems)
                Sheet.Take -> TakeSheet(player) { onDeleteTake(); sheet = null }
                Sheet.Key -> KeySheet(player.transpose, onTranspose)
                Sheet.Setup -> SetupSheet(player, micGranted, diagnostics, onMeasure, onPreset, onBufferBursts)
            }
        }
    }
}

/** Everything you can hear: your mic, first so it never needs scrolling to, the song (or its parts), your take. */
private fun strips(
    p: PracticeViewModel.Player,
    micLevel: androidx.compose.runtime.State<Float>,
    onPart: (Stem?, PracticeViewModel.Part) -> Unit,
    onSongDb: (Float) -> Unit,
    onTakeDb: (Float) -> Unit,
    onHearTake: (Boolean) -> Unit,
    onMonitor: (Boolean) -> Unit,
    onMonitorDb: (Float) -> Unit,
): List<Strip> = buildList {
    fun part(name: String, stem: Stem?, part: PracticeViewModel.Part) =
        Strip(name, part.db, part.on, { onPart(stem, part.copy(db = it)) }, { onPart(stem, part.copy(on = !part.on)) })
    add(Strip("Mic", p.monitorDb, p.monitor, onMonitorDb, { onMonitor(!p.monitor) }, maxDb = 12f, meter = micLevel))
    for ((stem, part) in p.stems) add(part(stem.name, stem, part))
    if (p.stems.isEmpty()) {
        // With no stems the song is all "the rest"; its switch mutes it.
        add(Strip("Song", p.songDb, p.rest.on, onSongDb, { onPart(null, p.rest.copy(on = !p.rest.on)) }))
    } else {
        add(part("Rest", null, p.rest))
    }
    add(Strip("Take", p.takeDb, p.hearTake, onTakeDb, { onHearTake(!p.hearTake) }, enabled = p.take != null))
}

@Composable
private fun Header(player: PracticeViewModel.Player, onBack: () -> Unit, onSetup: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(TopBarHeight).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Back" }) { BackChevron() }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(player.song.title, color = TextHi, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            player.song.artist?.let { Text(it, color = TextLo, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        IconButton(onClick = onSetup, modifier = Modifier.semantics { contentDescription = "Setup" }) { GearIcon() }
    }
}

/** Under the strip: how to make a loop, or the one there is. */
@Composable
private fun LoopLine(player: PracticeViewModel.Player, onClear: () -> Unit) {
    val a = player.loopA
    val b = player.loopB
    Row(Modifier.fillMaxWidth().height(36.dp), Arrangement.Center, Alignment.CenterVertically) {
        if (a == null || b == null) {
            Text("Drag across the strip to loop a part", color = TextLo, fontSize = 12.sp)
        } else {
            Text("Loop ${time(a)} – ${time(b)}", color = if (player.loopOn) TextHi else TextLo, fontSize = 12.sp)
            Text(
                "Clear",
                color = TextLo,
                fontSize = 12.sp,
                modifier = Modifier.clickable(enabled = !player.recording, onClick = onClear).padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun Time(player: PracticeViewModel.Player) {
    Row(Modifier.fillMaxWidth(), Arrangement.Center) {
        Text(time(player.position), color = TextHi, fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, modifier = Modifier.alignByBaseline())
        Text(
            when {
                !player.loaded -> "  loading…"
                player.recording -> "  recording ${time(player.recorded)}"
                else -> " / ${time(player.frames)}"
            },
            color = if (player.recording) TextHi else TextLo,
            fontSize = 13.sp,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

@Composable
private fun Transport(
    player: PracticeViewModel.Player,
    onRecord: () -> Unit,
    onSkip: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleLoop: () -> Unit,
) {
    val canSkip = player.loaded && !player.recording
    val canRecord = player.loaded && !player.measuring
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        OutlineButton(
            onRecord,
            Modifier.size(52.dp).semantics { contentDescription = if (player.recording) "Stop recording" else "Record" },
            enabled = canRecord,
            latched = player.recording,
        ) { RecordGlyph(player.recording, TextHi) }
        SkipKey(-5, canSkip, onSkip)
        OutlineButton(
            onTogglePlay,
            Modifier.size(width = 104.dp, height = 60.dp).semantics { contentDescription = if (player.playing) "Pause" else "Play" },
            shape = PillShape,
            enabled = player.loaded,
            primary = true,
        ) { PlayPauseGlyph(player.playing, TextHi, Modifier.size(20.dp)) }
        SkipKey(5, canSkip, onSkip)
        OutlineButton(
            onToggleLoop,
            Modifier.size(52.dp).semantics { contentDescription = if (player.loopOn) "Turn loop off" else "Turn loop on" },
            enabled = player.loopReady,
            latched = player.loopOn,
        ) { LoopGlyph(if (player.loopOn) TextHi else TextLo) }
    }
}

@Composable
private fun SkipKey(seconds: Int, enabled: Boolean, onSkip: (Int) -> Unit) {
    OutlineButton(
        { onSkip(seconds) },
        Modifier.size(44.dp).semantics { contentDescription = if (seconds < 0) "Back ${-seconds} seconds" else "Forward $seconds seconds" },
        enabled = enabled,
    ) { Text(signed(seconds), fontSize = 13.sp, color = TextHi) }
}

/** A ring around a dot; while recording, a square that breathes. */
@Composable
private fun RecordGlyph(recording: Boolean, color: Color) {
    if (recording) {
        val pulse by rememberInfiniteTransition(label = "rec")
            .animateFloat(1f, 0.35f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "rec")
        Canvas(Modifier.size(16.dp)) { drawRoundRect(Color.White.copy(alpha = pulse), cornerRadius = CornerRadius(3.dp.toPx())) }
    } else {
        Canvas(Modifier.size(22.dp)) {
            drawCircle(color, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.75.dp.toPx()))
            drawCircle(color, size.minDimension * 0.26f)
        }
    }
}

/** A racetrack with an arrowhead. */
@Composable
private fun LoopGlyph(color: Color) {
    Canvas(Modifier.size(width = 22.dp, height = 18.dp)) {
        val line = 1.75.dp.toPx()
        val top = size.height * 0.22f
        val h = size.height * 0.62f
        drawRoundRect(color, Offset(line / 2, top), Size(size.width - line, h), CornerRadius(h / 2), style = Stroke(line))
        val a = size.height * 0.2f
        drawPath(
            Path().apply {
                moveTo(center.x - a * 0.6f, top - a)
                lineTo(center.x + a * 0.6f, top)
                lineTo(center.x - a * 0.6f, top + a)
            },
            color,
            style = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}
