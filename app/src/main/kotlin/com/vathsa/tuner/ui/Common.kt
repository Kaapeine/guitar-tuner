package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Settings cog drawn in code (no icon library): 8 teeth around a ring. */
@Composable
fun GearIcon(modifier: Modifier = Modifier, color: Color = TextLo) {
    Canvas(modifier.size(22.dp)) {
        val r = size.minDimension / 2
        for (i in 0 until 8) {
            rotate(i * 45f) {
                drawRoundRect(
                    color,
                    topLeft = Offset(center.x - r * 0.17f, center.y - r),
                    size = Size(r * 0.34f, r * 0.5f),
                    cornerRadius = CornerRadius(r * 0.08f),
                )
            }
        }
        drawCircle(color, radius = r * 0.7f)
        drawCircle(Bg, radius = r * 0.3f)
    }
}

@Composable
private fun BackChevron() {
    Canvas(Modifier.size(12.dp)) {
        val w = size.width
        val h = size.height
        drawPath(
            Path().apply { moveTo(w * 0.7f, 0f); lineTo(w * 0.2f, h / 2); lineTo(w * 0.7f, h) },
            TextHi,
            style = Stroke(width = w * 0.16f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** Back button + title, for screens other than the tuner. */
@Composable
fun ScreenHeader(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { BackChevron() }
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextHi, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** Small grey heading above a group of settings. */
@Composable
fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        color = TextLo,
        modifier = Modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp),
    )
}

/** A rounded surface that groups rows, like a settings card. */
@Composable
fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface1)) { content() }
}

/** Round "−"/"+" style button. */
@Composable
fun StepButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(50))
            .background(Surface2)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val color = if (enabled) TextHi else TextLo.copy(alpha = 0.4f)
        // − and + as drawn icons: text glyphs sit on the baseline, not the centre.
        when (label) {
            "−" -> MinusIcon(Modifier.size(12.dp), color)
            "+" -> PlusIcon(Modifier.size(12.dp), color)
            else -> Text(label, fontSize = 20.sp, color = color)
        }
    }
}

/** Pill button: [primary] is filled light, otherwise grey. */
@Composable
fun PillButton(label: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val bg = if (primary && enabled) TextHi else Surface2
    val fg = when {
        !enabled -> TextLo.copy(alpha = 0.5f)
        primary -> Bg
        else -> TextHi
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, color = fg)
    }
}

/** Row of equal-width options with one selected, e.g. Guitar | Bass | Ukulele. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Surface1).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (o in options) {
            val on = o == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .background(if (on) Surface2 else Color.Transparent)
                    .clickable { onSelect(o) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), color = if (on) TextHi else TextLo, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}

/** Title, optional description and a switch; the whole row toggles. */
@Composable
fun SwitchRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, color = TextHi)
            if (description != null) Text(description, fontSize = 13.sp, color = TextLo)
        }
        androidx.compose.foundation.layout.Spacer(Modifier.size(12.dp))
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedThumbColor = Bg,
                checkedTrackColor = TextHi,
                uncheckedThumbColor = TextLo,
                uncheckedTrackColor = Surface2,
                uncheckedBorderColor = Surface2,
            ),
        )
    }
}

/**
 * The settings gear, pinned to the same spot on every screen (top-right of the safe area),
 * so it doesn't jump when switching tabs.
 */
@Composable
fun androidx.compose.foundation.layout.BoxScope.SettingsGear(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp)) {
        GearIcon()
    }
}

/** Text centred horizontally on the gear's row. */
@Composable
fun androidx.compose.foundation.layout.BoxScope.TopCenterLabel(text: String, color: Color) {
    Box(Modifier.align(Alignment.TopCenter).padding(top = 4.dp).size(width = 88.dp, height = 48.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 16.sp, color = color)
    }
}

/** Height the gear's row takes, for content laid out below it. */
val TopBarHeight = 52.dp
