package org.pocketlibre.android.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.LineField
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.text.Clock

@Immutable data class Hit(val timeMs: Long?, val label: String?, val snippet: String)
@Immutable data class Result(val recordingId: String, val title: String, val meta: String, val hits: List<Hit>)

/** [results] is null until there is something to search for. */
@Immutable data class SearchState(val query: String = "", val results: List<Result>? = null)

interface SearchActions {
    fun back() {}
    fun search(query: String) {}
    fun open(result: Result, hit: Hit?) {}
}

@Composable
fun SearchScreen(state: SearchState, actions: SearchActions, focus: Boolean = true) {
    val c = Pocket.colors
    val requester = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (focus && state.query.isEmpty()) requester.requestFocus() }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.statusBarsPadding().fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolButton(Icons.Back, "Back", actions::back)
            LineField(
                state.query, actions::search, Modifier.weight(1f).padding(start = 4.dp).focusRequester(requester), "Search everything", "Search", Type.title, line = false,
                options = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { manager.clearFocus() }),
            )
            if (state.query.isNotEmpty()) ToolButton(Icons.Close, "Clear", { actions.search(""); requester.requestFocus() }, tint = c.quiet)
        }
        Hairline()
        val results = state.results
        when {
            results == null -> Text("Find a word in your recordings: titles, transcripts, notes, tasks and marked moments.", Modifier.padding(Pocket.margin), style = Type.body, color = c.quiet)
            results.isEmpty() -> Text("Nothing found for “${state.query.trim()}”. Try a shorter word, or just its beginning.", Modifier.padding(Pocket.margin), style = Type.body, color = c.quiet)
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                results.forEach { r ->
                    item(r.recordingId) {
                        Column(Modifier.fillMaxWidth().clickable { actions.open(r, r.hits.firstOrNull { it.timeMs != null }) }.padding(horizontal = Pocket.margin).padding(top = 22.dp, bottom = 6.dp)) {
                            Text(r.title, Modifier.semantics { heading() }, style = Type.title, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(r.meta, style = Type.meta, color = c.quiet)
                        }
                    }
                    items(r.hits.take(MAX_HITS)) { hit ->
                        Row(Modifier.fillMaxWidth().clickable { actions.open(r, hit) }.heightIn(min = 48.dp).padding(horizontal = Pocket.margin, vertical = 8.dp)) {
                            Text(hit.timeMs?.let(Clock::short) ?: hit.label.orEmpty(), Modifier.widthIn(min = 58.dp).padding(top = 2.dp, end = 8.dp), style = Type.meta, color = if (hit.timeMs != null) c.action else c.quiet)
                            Text(marked(hit.snippet), Modifier.weight(1f), style = Type.label.copy(fontWeight = FontWeight.Normal, lineHeight = Type.body.lineHeight), color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (r.hits.size > MAX_HITS) item(r.recordingId + "more") {
                        Text("and ${r.hits.size - MAX_HITS} more in this recording", Modifier.padding(start = Pocket.margin + 58.dp, top = 4.dp), style = Type.meta, color = c.quiet)
                    }
                    item(r.recordingId + "line") { Hairline(Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp)) }
                }
            }
        }
    }
}

private const val MAX_HITS = 5

/** The found words arrive between two control characters. */
@Composable
private fun marked(snippet: String) = buildAnnotatedString {
    val c = Pocket.colors
    snippet.split('\u0001').forEachIndexed { i, part ->
        if (i == 0) append(part) else {
            withStyle(SpanStyle(background = c.tint, color = c.ink, fontWeight = FontWeight.Medium)) { append(part.substringBefore('\u0002')) }
            append(part.substringAfter('\u0002', ""))
        }
    }
}
