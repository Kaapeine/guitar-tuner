package com.vathsa.tuner.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vathsa.tuner.PracticeViewModel
import kotlin.math.abs
import kotlin.math.roundToInt

private const val FADER_MIN_DB = -30f
private const val TICKS = 21

/** One channel of the mixer. [meter] (dBFS), if given, lights the ticks instead of the level. */
class Strip(
    val name: String,
    val db: Float,
    val on: Boolean,
    val onDb: (Float) -> Unit,
    val onToggle: () -> Unit,
    val maxDb: Float = 6f,
    val enabled: Boolean = true,
    val meter: State<Float>? = null,
)

/** Channel strips side by side, centred; they scroll sideways once they'd get too narrow. */
@Composable
fun Mixer(strips: List<Strip>, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val w = (maxWidth / strips.size).coerceIn(60.dp, 84.dp)
        Row(Modifier.horizontalScroll(rememberScrollState()).fillMaxHeight()) {
            for (s in strips) key(s.name) { StripView(s, Modifier.width(w).fillMaxHeight()) }
        }
    }
}

@Composable
private fun StripView(s: Strip, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            s.db.roundToInt().let { if (it > 0) "+$it" else if (it < 0) "−${-it}" else "0" },
            fontSize = 12.sp,
            color = if (s.on && s.enabled) TextHi else TextLo.copy(alpha = if (s.enabled) 1f else 0.4f),
        )
        Fader(s, Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp))
        OutlineButton(
            s.onToggle,
            Modifier.fillMaxWidth().padding(horizontal = 4.dp).height(44.dp)
                .semantics { stateDescription = if (s.on) "On" else "Off" },
            shape = CardShape,
            enabled = s.enabled,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Lamp(s.on && s.enabled, 5.dp)
                Spacer(Modifier.height(4.dp))
                Text(
                    s.name,
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (s.on) TextHi else TextLo,
                )
            }
        }
    }
}

/**
 * A vertical fader between two columns of ticks. It moves by how far it's dragged, so touching it never
 * makes the level jump; double-tap goes back to 0 dB.
 */
@Composable
private fun Fader(s: Strip, modifier: Modifier) {
    val view = LocalView.current
    val cur by rememberUpdatedState(s)
    val span = s.maxDb - FADER_MIN_DB
    fun set(db: Float) {
        if (db == 0f && cur.db != 0f) view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        cur.onDb(db)
    }
    Canvas(
        modifier
            .semantics {
                contentDescription = "${s.name} level"
                stateDescription = "${s.db.roundToInt()} decibels"
                progressBarRangeInfo = ProgressBarRangeInfo(s.db, FADER_MIN_DB..s.maxDb)
                setProgress { v -> if (cur.enabled) cur.onDb(v.coerceIn(FADER_MIN_DB, cur.maxDb)); cur.enabled }
            }
            .pointerInput(s.enabled) { if (s.enabled) detectTapGestures(onDoubleTap = { set(0f) }) }
            .pointerInput(s.enabled, span) {
                if (!s.enabled) return@pointerInput
                var db = 0f
                detectVerticalDragGestures(onDragStart = { db = cur.db }) { change, dy ->
                    change.consume()
                    val travel = (size.height - 26.dp.toPx()).coerceAtLeast(1f)
                    db = (db - dy / travel * span).coerceIn(FADER_MIN_DB, cur.maxDb)
                    set(if (abs(db) < 0.7f) 0f else db) // rests at 0
                }
            },
    ) {
        val cap = Size(34.dp.toPx(), 26.dp.toPx())
        val travel = size.height - cap.height
        fun y(t: Float) = cap.height / 2 + (1 - t) * travel
        val at = (s.db - FADER_MIN_DB) / span
        val lit = when {
            !s.enabled -> -1f
            s.meter != null -> 1 - s.meter.value / PracticeViewModel.MIN_DB
            s.on -> at
            else -> -1f
        }
        for (i in 0 until TICKS) {
            val t = i / (TICKS - 1f)
            val c = if (lit > 0f && t <= lit + 1e-4f) Blue else LineStrong
            for (side in listOf(-1, 1)) {
                drawLine(
                    c,
                    Offset(center.x + side * 21.dp.toPx(), y(t)),
                    Offset(center.x + side * 25.dp.toPx(), y(t)),
                    2.dp.toPx(),
                    StrokeCap.Round,
                )
            }
        }
        // The slot, with a notch at 0 dB.
        drawLine(LineStrong, Offset(center.x, y(1f)), Offset(center.x, y(0f)), 1.dp.toPx())
        val zero = y(-FADER_MIN_DB / span)
        drawLine(TextLo, Offset(center.x - 9.dp.toPx(), zero), Offset(center.x + 9.dp.toPx(), zero), 1.dp.toPx())
        // The cap.
        val r = CornerRadius(6.dp.toPx())
        val top = Offset(center.x - cap.width / 2, y(at) - cap.height / 2)
        drawRoundRect(Bg, top, cap, r)
        drawRoundRect(if (s.on && s.enabled) TextLo else LineStrong, top, cap, r, style = Stroke(1.dp.toPx()))
        drawLine(
            if (s.on && s.enabled) TextHi else LineStrong,
            Offset(top.x + 7.dp.toPx(), y(at)),
            Offset(top.x + cap.width - 7.dp.toPx(), y(at)),
            2.dp.toPx(),
            StrokeCap.Round,
        )
    }
}
