package org.pocketlibre.android.ui.common

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.BoxWithConstraints
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.core.text.Clock
import org.pocketlibre.core.transcript.PeakMeter

/**
 * The whole recording as one strip of sound. Tap or slide anywhere to listen
 * from there; [onScrub] reports where the finger is, null when it lifts.
 */
@Composable
fun Waveform(
    peaks: ByteArray?,
    positionMs: Long,
    durationMs: Long,
    marks: List<Long>,
    onSeek: (Long) -> Unit,
    onScrub: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 72.dp,
) {
    val c = Pocket.colors
    val haptics = LocalHapticFeedback.current
    val seek by rememberUpdatedState(onSeek)
    val scrub by rememberUpdatedState(onScrub)
    var finger by remember { mutableFloatStateOf(-1f) }
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics {
                contentDescription = "Position in the recording"
                stateDescription = "${Clock.short(positionMs)} of ${Clock.short(durationMs)}"
                setProgress { seek((it * durationMs).toLong()); true }
            }
            .progressSemantics(if (durationMs > 0) positionMs.toFloat() / durationMs else 0f)
            .pointerInput(durationMs) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun at(x: Float) = ((x / size.width).coerceIn(0f, 1f) * durationMs).toLong()
                    val slide = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                    if (slide == null) {
                        // A tap, unless the finger went up or down the page instead.
                        val up = currentEvent.changes.firstOrNull { it.id == down.id }
                        if (up != null && !up.pressed && !up.isConsumed) {
                            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                            seek(at(up.position.x))
                        }
                        return@awaitEachGesture
                    }
                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                    var last = slide.position.x
                    finger = last
                    scrub(at(last))
                    val finished = horizontalDrag(down.id) { change ->
                        last = change.position.x
                        finger = last
                        scrub(at(last))
                        change.consume()
                    }
                    finger = -1f
                    if (finished) seek(at(last))
                    scrub(null)
                }
            },
    ) {
        val density = LocalDensity.current
        val pitch = with(density) { 5.dp.toPx() }
        val count = (constraints.maxWidth / pitch).toInt().coerceAtLeast(1)
        val bars = remember(peaks, count) { peaks?.let { PeakMeter.bars(it, count) } }
        // Grows under the finger and snaps back.
        val held by animateFloatAsState(if (finger >= 0) 1.12f else 1f, if (Pocket.still || finger < 0) snap() else spring(0.7f, 500f), label = "grip")
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val bar = 2.6.dp.toPx()
            val head = if (finger >= 0) finger.coerceIn(0f, size.width) else if (durationMs > 0) size.width * positionMs / durationMs else 0f
            val room = size.height - 10.dp.toPx()
            for (i in 0 until count) {
                val x = i * pitch + pitch / 2
                val h = (bars?.get(i) ?: 0f).let { if (bars == null) 2.dp.toPx() else (it * room).coerceAtLeast(3.dp.toPx()) }
                drawRoundRect(
                    if (x <= head) c.action else c.wave, Offset(x - bar / 2, (size.height - h) / 2), Size(bar, h), CornerRadius(bar / 2),
                )
            }
            for (m in marks) if (durationMs > 0) drawCircle(c.amber, 3.dp.toPx(), Offset(size.width * m / durationMs, 3.dp.toPx()))
            val grip = (if (finger >= 0) 7.dp.toPx() else 4.5.dp.toPx()) * held
            val x = head.coerceIn(grip, size.width - grip)
            drawRoundRect(c.action, Offset(x - 1.dp.toPx(), 6.dp.toPx()), Size(2.dp.toPx(), size.height - 12.dp.toPx()), CornerRadius(1.dp.toPx()))
            drawCircle(c.action, grip, Offset(x, size.height - grip))
        }
    }
}

/** A slim recorder with one button and one light. [searching] makes the light breathe. */
@Composable
fun RecorderDrawing(modifier: Modifier = Modifier, height: Dp = 208.dp, light: Color? = null, searching: Boolean = false) {
    val c = Pocket.colors
    val glow = if (searching && !Pocket.still) {
        rememberInfiniteTransition(label = "light").animateFloat(0.25f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "light").value
    } else 1f
    val face = if (c.dark) Color(0xFF2A302D) else Color(0xFFFFFEFB)
    val low = if (c.dark) Color(0xFF1D2320) else Color(0xFFE9E5DA)
    val lamp = light ?: c.action
    Canvas(modifier.size(height * 0.56f, height)) {
        val w = size.width
        val h = size.height
        val r = CornerRadius(w * 0.19f)
        val inset = w * 0.06f
        val body = Size(w - inset * 2, h - inset * 2)
        // Three soft steps stand in for a blurred shadow.
        for (i in 3 downTo 1) {
            drawRoundRect(Color.Black.copy(alpha = if (c.dark) 0.16f else 0.035f), Offset(inset - i, inset + i * 3.2f), Size(body.width + i * 2, body.height + i * 1.6f), r)
        }
        drawRoundRect(Brush.linearGradient(listOf(face, low), Offset.Zero, Offset(w, h)), Offset(inset, inset), body, r)
        drawRoundRect(c.keyEdge, Offset(inset, inset), body, r, style = Stroke(1.dp.toPx()))
        // Button
        val button = Offset(w / 2, h * 0.31f)
        val br = w * 0.215f
        drawCircle(lerp(low, Color.Black, if (c.dark) 0.35f else 0.10f), br + 2.dp.toPx(), button)
        drawCircle(Brush.verticalGradient(listOf(face, low), button.y - br, button.y + br), br, button)
        drawCircle(c.keyEdge, br, button, style = Stroke(1.dp.toPx()))
        // Light
        val at = Offset(w / 2, h * 0.53f)
        if (searching) drawCircle(lamp.copy(alpha = 0.22f * glow), 9.dp.toPx(), at)
        drawCircle(lamp.copy(alpha = if (searching) 0.35f + 0.65f * glow else 1f), 3.2.dp.toPx(), at)
        // Speaker holes
        for (row in 0 until 3) for (col in 0 until 7) {
            drawCircle(lerp(low, Color.Black, if (c.dark) 0.45f else 0.28f), 1.25.dp.toPx(), Offset(w / 2 + (col - 3) * w * 0.075f, h * 0.76f + (row - 1) * w * 0.075f))
        }
    }
}
