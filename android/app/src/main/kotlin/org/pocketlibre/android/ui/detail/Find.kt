package org.pocketlibre.android.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.LineField
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import java.text.Normalizer

/** Where a word was found: characters [start] until [end] of a paragraph as it is shown. */
@Immutable data class Match(val paragraph: Int, val start: Int, val end: Int)

/** A paragraph's lines as one text, the way it is drawn. */
val Paragraph.text: String get() = lines.joinToString(" ") { it.text }

/**
 * One character for one character, so positions stay right. Like the search
 * over all recordings, "gartnerei" finds "Gärtnerei".
 */
private fun fold(text: String): String {
    val out = CharArray(text.length)
    for (i in text.indices) {
        val ch = text[i]
        out[i] = if (ch.code < 128) ch.lowercaseChar() else Normalizer.normalize(ch.toString(), Normalizer.Form.NFD).first().lowercaseChar()
    }
    return String(out)
}

fun findIn(paragraphs: List<Paragraph>, query: String): List<Match> {
    val wanted = fold(Normalizer.normalize(query.trim(), Normalizer.Form.NFC))
    if (wanted.isEmpty()) return emptyList()
    return paragraphs.flatMapIndexed { i, p ->
        val text = fold(p.text)
        generateSequence(text.indexOf(wanted)) { text.indexOf(wanted, it + wanted.length) }.takeWhile { it >= 0 }.map { Match(i, it, it + wanted.length) }.toList()
    }
}

/** Finding words in one transcript: what was typed, what was found, and which one is shown. */
@Stable
class Finder(open: Boolean = false, query: String = "", at: Int = 0) {
    var open by mutableStateOf(open)
        private set
    var query by mutableStateOf(query)
        private set
    var matches by mutableStateOf(emptyList<Match>())
        private set
    var at by mutableIntStateOf(at)
        private set
    /** Counts up with every step, so going from the only match to itself scrolls back to it. */
    var jump by mutableIntStateOf(0)
        private set
    private var paragraphs: List<Paragraph> = emptyList()

    val current: Match? get() = if (open) matches.getOrNull(at) else null

    fun start() { open = true }
    fun close() { open = false; query = ""; matches = emptyList(); at = 0 }

    fun search(text: String) {
        query = text
        at = 0
        matches = findIn(paragraphs, text)
    }

    /** The transcript changed, for example because a line was corrected. */
    fun search(paragraphs: List<Paragraph>) {
        this.paragraphs = paragraphs
        matches = findIn(paragraphs, query)
        at = at.coerceIn(0, (matches.size - 1).coerceAtLeast(0))
    }

    fun step(by: Int) {
        if (matches.isEmpty()) return
        at = (at + by).mod(matches.size)
        jump++
    }

    companion object {
        val Saver = listSaver<Finder, Any>({ listOf(it.open, it.query, it.at) }, { Finder(it[0] as Boolean, it[1] as String, it[2] as Int) })
    }
}

/** Takes the place of the tabs while it is open, so nothing on the page moves. */
@Composable
fun FindBar(find: Finder) {
    val c = Pocket.colors
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { if (find.query.isEmpty()) requester.requestFocus() }
    Column(Modifier.height(TABS).background(c.paper)) {
        Row(Modifier.weight(1f).padding(start = Pocket.margin, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            LineField(
                find.query, find::search, Modifier.weight(1f).focusRequester(requester), "Find a word", "Find in this transcript", line = false,
                options = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { focus.clearFocus() }),
            )
            if (find.query.isNotBlank()) {
                val none = find.matches.isEmpty()
                Text(
                    if (none) "None" else "${find.at + 1} / ${find.matches.size}",
                    Modifier.padding(horizontal = 6.dp).semantics {
                        liveRegion = LiveRegionMode.Polite
                        contentDescription = if (none) "Not found" else "${find.at + 1} of ${find.matches.size}"
                    },
                    style = Type.meta, color = c.quiet, maxLines = 1,
                )
            }
            val some = find.matches.isNotEmpty()
            ToolButton(Icons.Up, "Previous", { focus.clearFocus(); find.step(-1) }, enabled = some)
            ToolButton(Icons.Down, "Next", { focus.clearFocus(); find.step(1) }, enabled = some)
            ToolButton(Icons.Close, "Close", { focus.clearFocus(); find.close() }, tint = c.quiet)
        }
        Hairline()
    }
}

/**
 * Brings the line with [match] into the upper part of the page, unless it can be
 * read already. The page always starts with a whole line, right below the bar.
 * [below] is the space under a paragraph's text.
 */
internal suspend fun LazyListState.reveal(match: Match, layouts: Map<Int, TextLayoutResult>, below: Int, calm: Boolean) {
    val index = match.paragraph + HEADERS
    fun item() = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (item() == null) {
        if (calm) scrollToItem(index) else animateScrollToItem(index)
        withFrameNanos { }
    }
    val item = item() ?: return
    val layout = layouts[match.paragraph] ?: return
    val line = layout.getLineForOffset(match.start.coerceAtMost(layout.layoutInput.text.length))
    // The text sits at the bottom of its item, below the name and time.
    val text = item.offset + item.size - below - layout.size.height
    val y = text + layout.getLineTop(line)
    if (y >= 0 && y <= layoutInfo.viewportEndOffset * 0.8f) return
    val first = (0..line).first { layout.getLineTop(it) >= layout.getLineTop(line) - layoutInfo.viewportEndOffset / 4 }
    val by = if (first == 0) item.offset.toFloat() else text + layout.getLineTop(first)
    if (calm) scrollBy(by) else animateScrollBy(by)
}
