package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.PracticeViewModel
import com.vathsa.tuner.audio.SongLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun PracticeLibraryScreen(
    songs: List<SongLibrary.Song>,
    library: SongLibrary,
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
    val busy = import.progress != null
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopCenterLabel("Practice", TextLo)
        if (!busy && songs.isNotEmpty()) {
            IconButton(
                onClick = onAdd,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp).semantics { contentDescription = "Add song" },
            ) { PlusIcon(Modifier.size(18.dp)) }
        }
        Column(Modifier.fillMaxSize().padding(top = TopBarHeight)) {
            if (!micGranted) Notice("Practice needs the microphone, to record you and let you hear yourself.", "Allow", onRequestPermission)
            import.error?.let { Notice(it, "OK", onDismissError) }
            import.progress?.let { p ->
                Notice("Importing…", "Cancel", onCancelImport)
                LinearProgressIndicator(
                    progress = { p },
                    color = Blue,
                    trackColor = LineStrong,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
            }
            if (songs.isEmpty()) {
                if (!busy) Empty(onAdd, Modifier.weight(1f))
            } else {
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(songs, key = { it.id }) { s -> SongCard(s, library, { onOpen(s) }, { confirmDelete = s }) }
                }
            }
        }
    }
    confirmDelete?.let { song ->
        ConfirmDialog(
            title = "Delete \"${song.title}\"?",
            text = "Its stems and your take go too. The original file on your phone isn't touched.",
            confirm = "Delete",
            onConfirm = { onDelete(song); confirmDelete = null },
            onDismiss = { confirmDelete = null },
        )
    }
}

private class SongInfo(val peaks: FloatArray, val extras: List<String>)

@Composable
private fun SongCard(song: SongLibrary.Song, library: SongLibrary, onOpen: () -> Unit, onDelete: () -> Unit) {
    val info by produceState<SongInfo?>(null, song.id) {
        value = withContext(Dispatchers.IO) {
            SongInfo(
                library.peaks(song),
                listOfNotNull("stems".takeIf { library.stems(song).isNotEmpty() }, "take".takeIf { library.take(song) != null }),
            )
        }
    }
    Column(
        Modifier.fillMaxWidth().bordered(CardShape).clickable(onClick = onOpen)
            .padding(start = 18.dp, top = 8.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(song.title, color = TextHi, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (listOfNotNull(song.artist, time(song.frames)) + info?.extras.orEmpty()).joinToString(" · "),
                    color = TextLo,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.semantics { contentDescription = "Delete ${song.title}" }) {
                Canvas(Modifier.size(10.dp)) {
                    val w = 1.5.dp.toPx()
                    drawLine(TextLo, Offset.Zero, Offset(size.width, size.height), w)
                    drawLine(TextLo, Offset(size.width, 0f), Offset(0f, size.height), w)
                }
            }
        }
        WaveformThumb(info?.peaks ?: FloatArray(0), song.frames, Modifier.fillMaxWidth().padding(end = 18.dp, top = 6.dp).height(32.dp))
    }
}

@Composable
private fun Empty(onAdd: () -> Unit, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        OutlineButton(
            onAdd, Modifier.size(96.dp).semantics { contentDescription = "Add song" }, primary = true,
        ) { PlusIcon(Modifier.size(28.dp)) }
        Spacer(Modifier.height(24.dp))
        Text("Add a song", color = TextHi, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(
            "Pick an MP3 or any audio file. Loop it, change its key, pull out the vocals or guitar, and record yourself over it.",
            color = TextLo,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun Notice(text: String, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = TextHi, fontSize = 13.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = onAction) { Text(action, color = TextHi, fontWeight = FontWeight.Bold) }
    }
}
