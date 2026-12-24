package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Back to the home screen, at the top-left of every tool. */
@Composable
fun BoxScope.BackButton(onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.align(Alignment.TopStart).padding(top = 4.dp, start = 4.dp).semantics { contentDescription = "Back" },
    ) { BackChevron() }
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
