package com.vathsa.tuner.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.dsp.CustomTunings
import com.vathsa.tuner.dsp.Instrument
import com.vathsa.tuner.dsp.Note
import com.vathsa.tuner.dsp.Tuning

/**
 * Create or edit a custom tuning. [original] null = new.
 * [takenNames]: names it can't use (presets and other custom tunings).
 */
@Composable
fun TuningEditorScreen(
    original: Tuning?,
    takenNames: List<String>,
    onBack: () -> Unit,
    onSave: (Tuning) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val start = original ?: CustomTunings.starter(Instrument.Guitar)
    var name by rememberSaveable(original?.name) { mutableStateOf(original?.name ?: "") }
    var instrument by rememberSaveable(original?.name) { mutableStateOf(start.instrument) }
    var flats by rememberSaveable(original?.name) { mutableStateOf(start.flats) }
    // MIDI numbers, low string first. IntArray so it survives rotation.
    var midis by rememberSaveable(original?.name) { mutableStateOf(start.strings.map { it.midi }.toIntArray()) }

    val strings = midis.map(::Note)
    val problem = CustomTunings.problem(name, strings, instrument, takenNames)

    fun setString(i: Int, midi: Int) {
        midis = midis.copyOf().also { it[i] = midi }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader(if (original == null) "New tuning" else "Edit tuning", onBack)

        SectionLabel("Name")
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(CustomTunings.MAX_NAME_LENGTH) },
            singleLine = true,
            placeholder = { Text("e.g. Open D", color = TextLo) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = TextHi,
                unfocusedBorderColor = Surface2,
                cursorColor = TextHi,
                focusedTextColor = TextHi,
                unfocusedTextColor = TextHi,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        SectionLabel("Instrument")
        Segmented(Instrument.entries, instrument, { it.label }) { inst ->
            if (inst == instrument) return@Segmented
            instrument = inst
            // Keep the strings if they all still fit; otherwise start from its standard tuning.
            if (!strings.all { CustomTunings.fits(it, inst) }) {
                val s = CustomTunings.starter(inst)
                midis = s.strings.map { it.midi }.toIntArray()
                flats = s.flats
            }
        }

        SectionLabel("Strings, lowest first")
        Card {
            for ((i, n) in strings.withIndex()) {
                if (i > 0) HorizontalDivider(color = Surface2)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("${strings.size - i}", fontSize = 13.sp, color = TextLo, modifier = Modifier.width(28.dp))
                    Text(
                        n.name(flats) + n.octave,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (CustomTunings.fits(n, instrument)) TextHi else TextLo,
                        modifier = Modifier.weight(1f),
                    )
                    StepButton("−", enabled = CustomTunings.fits(Note(n.midi - 1), instrument)) { setString(i, n.midi - 1) }
                    Spacer(Modifier.width(8.dp))
                    StepButton("+", enabled = CustomTunings.fits(Note(n.midi + 1), instrument)) { setString(i, n.midi + 1) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // A new top string starts a fourth above the current top one, like most tunings.
            val next = midis.lastOrNull()?.let { Note(it + 5) }
            PillButton(
                "+ String",
                enabled = midis.size < CustomTunings.MAX_STRINGS && next != null && CustomTunings.fits(next, instrument),
            ) { midis = midis + next!!.midi }
            PillButton("− String", enabled = midis.size > CustomTunings.MIN_STRINGS) { midis = midis.copyOf(midis.size - 1) }
        }

        SectionLabel("Display")
        Card {
            Row(
                Modifier.fillMaxWidth().clickable { flats = !flats }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Use flats", fontSize = 16.sp, color = TextHi)
                    Text("Show Eb, Bb… instead of D#, A#…", fontSize = 13.sp, color = TextLo)
                }
                Switch(
                    checked = flats,
                    onCheckedChange = { flats = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Bg,
                        checkedTrackColor = TextHi,
                        uncheckedThumbColor = TextLo,
                        uncheckedTrackColor = Surface2,
                        uncheckedBorderColor = Surface2,
                    ),
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        if (problem != null) {
            Text(problem, fontSize = 14.sp, color = TextLo, modifier = Modifier.padding(bottom = 12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PillButton("Save", primary = true, enabled = problem == null) {
                onSave(Tuning(CustomTunings.cleanName(name), strings, flats, instrument))
            }
            if (onDelete != null) {
                // Two taps, so a stray tap can't lose a tuning.
                var armed by rememberSaveable { mutableStateOf(false) }
                PillButton(if (armed) "Tap again to delete" else "Delete") { if (armed) onDelete() else armed = true }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
