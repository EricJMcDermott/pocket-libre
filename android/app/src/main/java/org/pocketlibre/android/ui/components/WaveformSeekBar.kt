package org.pocketlibre.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier.modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun WaveformSeekBar(
    progress: Float,
    onSeek: (Float) -> Unit,
    amplitudes: FloatArray? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val waves = remember(amplitudes) {
        amplitudes ?: FloatArray(64) { i ->
            0.25f + 0.75f * kotlin.math.abs(sin(i * 0.37f + Random(42).nextFloat()))
        }
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(56.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    onSeek((offset.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    onSeek((change.position.x / size.width).coerceIn(0f, 1f))
                }
            },
    ) {
        val barWidth = size.width / (waves.size * 1.6f)
        val gap = barWidth * 0.6f
        val midY = size.height / 2f
        waves.forEachIndexed { i, amp ->
            val x = i * (barWidth + gap) + barWidth / 2f
            val h = amp * size.height * 0.9f
            val played = i.toFloat() / waves.size <= progress
            drawLine(
                color = if (played) scheme.primary else scheme.outline,
                start = Offset(x, midY - h / 2f),
                end = Offset(x, midY + h / 2f),
                strokeWidth = barWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}
