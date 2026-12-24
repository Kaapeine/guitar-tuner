package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The app's tools, in switcher order. */
enum class Tool(val label: String) { Tuner("Tuner"), Metronome("Metronome"), Practice("Practice") }

/** Menu button (three lines) at the top-left of every tool screen; opens the sidebar. */
@Composable
fun BoxScope.MenuButton(onClick: () -> Unit) {
    MenuButton(onClick, Modifier.align(Alignment.TopStart).padding(top = 4.dp, start = 4.dp))
}

/** The same button, for a screen that places it itself. */
@Composable
fun MenuButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    IconButton(onClick = onClick, modifier = modifier.semantics { contentDescription = "Menu" }, enabled = enabled) {
        Canvas(Modifier.size(width = 20.dp, height = 14.dp)) {
            val line = 2.dp.toPx()
            for (y in listOf(0f, size.height / 2, size.height)) {
                val yy = y.coerceIn(line / 2, size.height - line / 2)
                drawLine(TextLo, Offset(0f, yy), Offset(size.width, yy), line, StrokeCap.Round)
            }
        }
    }
}

private val DrawerShape = RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp)

/**
 * The sidebar: the logo, every tool, then Settings. The current tool is marked with a filled lamp
 * (the app's repeated circle), the others with an outline. [onFilm] is null except in debug builds;
 * [current] is null on the Film screen itself.
 */
@Composable
fun AppDrawer(current: Tool?, onTool: (Tool) -> Unit, onSettings: () -> Unit, onFilm: (() -> Unit)? = null) {
    ModalDrawerSheet(
        drawerContainerColor = Bg,
        drawerShape = DrawerShape,
        modifier = Modifier.width(280.dp).border(1.dp, BlueDark, DrawerShape),
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 24.dp), contentAlignment = Alignment.Center) {
            LissajousLogo(Modifier.size(40.dp))
        }
        for (t in Tool.entries) DrawerRow(t.label, selected = t == current) { onTool(t) }
        if (onFilm != null) DrawerRow("Film", selected = current == null, onClick = onFilm)
        HorizontalDivider(color = Line, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
        DrawerRow("Settings", selected = false, lamp = false, onClick = onSettings)
    }
}

@Composable
private fun DrawerRow(label: String, selected: Boolean, lamp: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(CardShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (lamp) {
            Canvas(Modifier.size(12.dp)) {
                val r = size.minDimension / 2 - 1.dp.toPx()
                if (selected) drawCircle(Blue, r) else drawCircle(TextLo, r, style = Stroke(1.5.dp.toPx()))
            }
        } else {
            Spacer(Modifier.size(12.dp))
        }
        Spacer(Modifier.width(16.dp))
        Text(label, fontSize = 15.sp, color = TextHi, modifier = Modifier.blueUnderline(selected))
    }
}

/**
 * Icon for the metronome face toggle, showing the face you'd switch *to*: a pendulum (rod and
 * weight on a pivot) or a dial (ring with an indicator). [locked] adds a small dot: Pro only.
 */
@Composable
fun FaceIcon(showPendulum: Boolean, locked: Boolean, color: Color = TextLo) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val line = 1.6.dp.toPx()
        if (showPendulum) {
            // Rod tilted a little, pivot at the bottom, weight on the rod.
            val pivot = Offset(w * 0.5f, w * 0.92f)
            val top = Offset(w * 0.68f, w * 0.08f)
            drawLine(color, pivot, top, line, StrokeCap.Round)
            drawCircle(color, w * 0.08f, pivot)
            val wt = Offset(pivot.x + (top.x - pivot.x) * 0.62f, pivot.y + (top.y - pivot.y) * 0.62f)
            drawRect(color, Offset(wt.x - w * 0.16f, wt.y - w * 0.08f), androidx.compose.ui.geometry.Size(w * 0.32f, w * 0.16f))
        } else {
            drawCircle(color, w * 0.42f, style = Stroke(line))
            drawCircle(color, w * 0.07f, Offset(w * 0.5f, w * 0.22f))
        }
        if (locked) drawCircle(Blue, w * 0.09f, Offset(w * 0.92f, w * 0.1f))
    }
}

/** What Pro unlocks, shown when a locked feature is tapped. Billing isn't in yet. */
@Composable
fun ProSheetContent(feature: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        Text("$feature is part of Pro", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextHi)
        Text(description, fontSize = 13.sp, color = TextLo, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
        Text(
            "Pro also includes the full tuning library, custom tunings and the advanced metronome. One-time purchase.",
            fontSize = 12.sp,
            color = TextLo,
            modifier = Modifier.padding(bottom = 20.dp),
        )
        Box(Modifier.align(Alignment.CenterHorizontally)) {
            PillButton("Unlock Pro · coming soon", primary = true, enabled = false) {}
        }
    }
}

/** The app's mark: the 3:2 Lissajous from the launcher icon (x = sin(3t + π/2), y = sin(2t)). */
@Composable
fun LissajousLogo(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val amp = size.minDimension / 2 - 1.5.dp.toPx()
        val path = Path()
        for (i in 0..240) {
            val t = 2 * Math.PI * i / 240
            val x = center.x + amp * kotlin.math.cos(3 * t).toFloat()
            val y = center.y + amp * kotlin.math.sin(2 * t).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, TextHi, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
