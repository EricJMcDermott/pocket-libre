package org.pocketlibre.android.ui.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.theme.Pocket

/**
 * Where a page goes under a bar of [height]. A line of text that reaches it fades
 * away as a whole, so wherever scrolling stops, no half letters stick out below.
 */
class Edge(val list: LazyListState, val height: Dp) {
    internal var page: LayoutCoordinates? = null

    /** How much of what is at [part] is under the bar, which takes [bar] pixels. */
    internal fun covered(part: LayoutCoordinates?, bar: Float): Float {
        // Moving a list doesn't draw its items again by itself; reading these does.
        list.firstVisibleItemIndex
        list.firstVisibleItemScrollOffset
        val page = page?.takeIf { it.isAttached } ?: return 0f
        return if (part?.isAttached == true) bar - page.localPositionOf(part, Offset.Zero).y else 0f
    }
}

/** Null on pages without such a bar. */
val LocalEdge = staticCompositionLocalOf<Edge?> { null }

fun Modifier.page(edge: Edge) = onPlaced { edge.page = it }

/** How much of a line is gone once [share] of its height is covered: all of it by the time its letters are reached. */
internal fun faded(share: Float) = ((share - 0.08f) / 0.14f).coerceIn(0f, 1f)

/** Fades line by line where [lines] says so, with [bottom] below the last one; otherwise as a whole, which starts [inset] below the top. */
@Composable
fun Modifier.fadesUnder(inset: Dp = 0.dp, bottom: Dp = 0.dp, lines: (() -> TextLayoutResult?)? = null): Modifier {
    val edge = LocalEdge.current ?: return this
    val paper = Pocket.colors.paper
    val place = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onPlaced { place[0] = it }.drawWithContent {
        drawContent()
        val covered = edge.covered(place[0], edge.height.toPx())
        if (covered <= 0f || covered >= size.height) return@drawWithContent
        fun hide(from: Float, to: Float, gone: Float) = drawRect(paper, Offset(0f, from), Size(size.width, to - from), alpha = gone)
        val layout = lines?.invoke()
        // Text sits at the bottom of what is around it, for example a name.
        val text = if (layout == null) size.height else size.height - bottom.toPx() - layout.size.height
        if (covered < text) hide(0f, text, ((covered - inset.toPx()) / 4.dp.toPx()).coerceIn(0f, 1f))
        else if (layout != null) for (i in 0 until layout.lineCount) {
            val from = text + layout.getLineTop(i)
            val to = text + layout.getLineBottom(i)
            if (covered > from && covered < to) hide(from, to, faded((covered - from) / (to - from)))
        }
    }
}
