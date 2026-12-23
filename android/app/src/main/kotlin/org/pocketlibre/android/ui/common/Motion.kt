package org.pocketlibre.android.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.theme.Pocket

/** Whether this process has greeted anyone yet. */
private var greeted = false

/** The mark comes up softly when the app is started, once, and not when Android merely brings the app back. */
@Composable
fun Modifier.greeting(): Modifier {
    var seen by rememberSaveable { mutableStateOf(false) }
    val still = Pocket.still
    val shown = remember { Animatable(if (seen || greeted || still) 1f else 0f) }
    LaunchedEffect(Unit) {
        seen = true
        greeted = true
        shown.animateTo(1f, tween(280))
    }
    return graphicsLayer {
        alpha = shown.value
        scaleX = 0.96f + 0.04f * shown.value
        scaleY = scaleX
    }
}

/** The two faces of the play key, one turning into the other. */
@Composable
fun PlayPause(playing: Boolean, size: Dp, tint: Color, modifier: Modifier = Modifier) {
    val on by animateFloatAsState(if (playing) 1f else 0f, if (Pocket.still) snap() else spring(0.86f, 400f), label = "play")
    @Composable fun face(icon: androidx.compose.ui.graphics.vector.ImageVector, share: () -> Float) = Icon(
        icon, null,
        Modifier.size(size).graphicsLayer {
            alpha = share().coerceIn(0f, 1f)
            scaleX = 0.8f + 0.2f * share()
            scaleY = scaleX
        },
        tint = tint,
    )
    Box(modifier) {
        face(Icons.Play) { 1f - on }
        face(Icons.Pause) { on }
    }
}

/** A row that goes on beyond the edge fades out there instead of being cut off. */
@Composable
fun Modifier.fadingEnds(scroll: ScrollState, width: Dp = 16.dp): Modifier {
    val paper = Pocket.colors.paper
    val clear = paper.copy(alpha = 0f)
    return drawWithContent {
        drawContent()
        val w = width.toPx()
        if (scroll.canScrollBackward) drawRect(Brush.horizontalGradient(listOf(paper, clear), 0f, w), Offset.Zero, Size(w, size.height))
        if (scroll.canScrollForward) drawRect(Brush.horizontalGradient(listOf(clear, paper), size.width - w, size.width), Offset(size.width - w, 0f), Size(w, size.height))
    }
}
