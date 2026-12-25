package com.vathsa.tuner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** [file] is the licence's text, in assets/licenses. */
private class Credit(val name: String, val what: String, val licence: String, val file: String)

/** Keep in step with NOTICE.md. */
private val CREDITS = listOf(
    Credit("Demucs", "Separates songs into stems. Meta Platforms; ONNX version by StemSplitio, modified for this app", "MIT", "demucs"),
    Credit("ONNX Runtime", "Runs the stem model. Microsoft", "MIT", "onnxruntime"),
    Credit("Signalsmith Stretch", "Changes a song's key. Signalsmith Audio", "MIT", "signalsmith-stretch"),
    Credit("Signalsmith Linear", "Used by Signalsmith Stretch. Signalsmith Audio", "MIT", "signalsmith-linear"),
    Credit("Oboe", "Low-latency audio. The Android Open Source Project", "Apache 2.0", "apache-2.0"),
    Credit("AndroidX and Jetpack Compose", "The app's screens. The Android Open Source Project", "Apache 2.0", "apache-2.0"),
    Credit("Kotlin", "Language and coroutines. JetBrains and contributors", "Apache 2.0", "apache-2.0"),
    Credit("Space Mono", "The font. The Space Mono Project Authors", "SIL Open Font License 1.1", "space-mono"),
)

/** Other people's work in the app. Tapping one shows its licence. */
@Composable
fun CreditsScreen(onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader("Credits", onBack)
        Text("Tap one to read its licence.", fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
        Card {
            for ((i, c) in CREDITS.withIndex()) {
                if (i > 0) HorizontalDivider(color = Line)
                Column(
                    Modifier.fillMaxWidth().clickable { open = if (open == c.name) null else c.name }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(c.name, fontSize = 15.sp, color = TextHi)
                    Text(c.what, fontSize = 12.sp, color = TextLo)
                    Text(c.licence, fontSize = 12.sp, color = TextLo)
                    if (open == c.name) {
                        val text = remember(c) { assets.open("licenses/${c.file}.txt").bufferedReader().use { it.readText().trim() } }
                        Text(text, fontSize = 11.sp, lineHeight = 15.sp, color = TextLo, modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
