package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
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
fun BackChevron() {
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
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextHi, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** Small uppercase grey-blue heading, quieter than what it labels. */
@Composable
fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = TextLo,
        modifier = Modifier.padding(top = 32.dp, bottom = 8.dp),
    )
}

/** A thin border around a group of rows. */
@Composable
fun Card(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().bordered(CardShape)) { content() }
}

/** Round "−"/"+" style button. */
@Composable
fun StepButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlineButton(onClick, Modifier.size(40.dp), enabled = enabled) {
        // − and + as drawn icons: text glyphs sit on the baseline, not the centre.
        when (label) {
            "−" -> MinusIcon(Modifier.size(12.dp))
            "+" -> PlusIcon(Modifier.size(12.dp))
            else -> Text(label, fontSize = 20.sp, color = TextHi)
        }
    }
}

/** Text button: [primary] is filled blue, for a screen's main action. */
@Composable
fun PillButton(label: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    OutlineButton(onClick, shape = PillShape, enabled = enabled, primary = primary) {
        Text(
            label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = TextHi,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

/** Row of equal-width options, the selected one filled blue, e.g. Guitar | Bass | Ukulele. */
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (o in options) {
            val on = o == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(PillShape)
                    .background(if (on) Blue else Color.Transparent)
                    .border(1.dp, if (on) Blue else LineStrong, PillShape)
                    .clickable { onSelect(o) }
                    .padding(horizontal = 4.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label(o), fontSize = 12.sp, maxLines = 1, color = if (on) TextHi else TextLo)
            }
        }
    }
}

@Composable
fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = TextHi,
    checkedTrackColor = Blue,
    checkedBorderColor = Blue,
    uncheckedThumbColor = TextLo,
    uncheckedTrackColor = Color.Transparent,
    uncheckedBorderColor = LineStrong,
)

/**
 * Bottom sheet: a black panel with a thin dark blue border. However long its content, some of the screen
 * stays visible above it, so it reads as a panel to swipe away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanelSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
    val maxHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * 0.82f
    // The border is drawn on our own column, so it moves with the sheet.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = shape,
        containerColor = Color.Transparent,
        contentColor = TextHi,
        scrimColor = Color.Black.copy(alpha = 0.7f),
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).bordered(shape, BlueDark).navigationBarsPadding()) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).padding(vertical = 14.dp)
                    .size(width = 40.dp, height = 4.dp).clip(PillShape).background(TextLo),
            )
            content()
        }
    }
}

/** Yes/no question in a bordered panel. */
@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(1.dp, BlueDark, PanelShape),
        shape = PanelShape,
        containerColor = Bg,
        title = { Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = TextHi) },
        text = { Text(text, fontSize = 13.sp, color = TextLo) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, fontWeight = FontWeight.Bold, color = TextHi) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextLo) } },
    )
}

/** Title, optional description and a switch; the whole row toggles. */
@Composable
fun SwitchRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = TextHi)
            if (description != null) Text(description, fontSize = 12.sp, color = TextLo)
        }
        androidx.compose.foundation.layout.Spacer(Modifier.size(12.dp))
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = switchColors(),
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
        Text(text, fontSize = 15.sp, color = color)
    }
}

/** Height the gear's row takes, for content laid out below it. */
val TopBarHeight = 52.dp
