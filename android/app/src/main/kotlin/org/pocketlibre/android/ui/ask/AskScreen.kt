package org.pocketlibre.android.ui.ask

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.Icons
import org.pocketlibre.android.ui.common.Key
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.ToolButton
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.ai.Citations
import org.pocketlibre.core.text.Clock

@Immutable data class Cite(val recordingId: String, val timeMs: Long, val title: String?)
@Immutable data class Bubble(val id: String, val fromUser: Boolean, val text: String, val cites: Map<String, Cite> = emptyMap(), val streaming: Boolean = false, val interrupted: Boolean = false)

@Immutable
data class AskState(
    val loaded: Boolean = true,
    /** What the questions are about. */
    val about: String = "",
    val left: String? = null,
    val nothing: Boolean = false,
    val hasKey: Boolean = true,
    val bubbles: List<Bubble> = emptyList(),
    val running: Boolean = false,
    val problem: String? = null,
    val canRetry: Boolean = false,
    val toSettings: Boolean = false,
)

interface AskActions {
    fun back() {}
    fun ask(question: String) {}
    fun stop() {}
    fun retry() {}
    fun dismissProblem() {}
    fun clear() {}
    fun settings() {}
    fun open(cite: Cite) {}
}

@Composable
fun AskScreen(state: AskState, actions: AskActions, suggestions: List<String> = SUGGESTIONS, quote: String? = null) {
    val c = Pocket.colors
    // With something quoted, only the question itself is missing: the cursor waits right below.
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(quote?.let { "“$it”\n" }.orEmpty().let { TextFieldValue(it, TextRange(it.length)) }) }
    val field = remember { FocusRequester() }
    if (quote != null && state.loaded && state.hasKey && !state.nothing) LaunchedEffect(Unit) { field.requestFocus() }
    var menu by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val last = state.bubbles.lastOrNull()
    LaunchedEffect(state.bubbles.size, last?.streaming, state.problem) { if (state.bubbles.isNotEmpty()) list.animateScrollToItem(list.layoutInfo.totalItemsCount.coerceAtLeast(1) - 1) }

    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(actions::back, "Ask") {
            if (state.bubbles.isNotEmpty()) Box {
                ToolButton(Icons.More, "More", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = c.key) {
                    DropdownMenuItem({ Text("Start over", style = Type.body) }, { menu = false; actions.clear() })
                }
            }
        }
        Column(Modifier.padding(horizontal = Pocket.margin).padding(bottom = 12.dp)) {
            Text(state.about, style = Type.meta, color = c.quiet)
            if (state.left != null) Text(state.left, Modifier.padding(top = 2.dp), style = Type.meta, color = c.quiet)
        }
        Hairline()
        if (!state.loaded) return@Column
        if (!state.hasKey) {
            Setup(actions, Modifier.weight(1f))
            return@Column
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, PaddingValues(horizontal = Pocket.margin, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (state.nothing) {
                item("nothing") { Text("There's nothing to ask about yet. A recording needs a transcript first, and must not be set to “Never send to Claude”.", style = Type.body, color = c.quiet) }
            } else if (state.bubbles.isEmpty()) {
                item("start") {
                    Column {
                        Text("What would you like to know?", style = Type.heading, color = c.ink)
                        Text("Claude answers from the transcript and shows where each answer was said.", Modifier.padding(top = 6.dp, bottom = 12.dp), style = Type.body, color = c.quiet)
                        suggestions.forEach { s ->
                            Hairline()
                            Row(Modifier.fillMaxWidth().clickable { actions.ask(s) }.heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) { Text(s, style = Type.body, color = c.action) }
                        }
                        Hairline()
                    }
                }
            }
            items(state.bubbles, { it.id }) { BubbleView(it, actions) }
            if (state.problem != null) {
                item("problem") {
                    Notice(
                        state.problem, action = if (state.toSettings) "Open settings" else if (state.canRetry) "Try again" else null,
                        onAction = { if (state.toSettings) actions.settings() else actions.retry() }, onDismiss = actions::dismissProblem,
                    )
                }
            }
        }
        if (!state.nothing) {
            val ready = draft.text.isNotBlank()
            Row(
                Modifier.fillMaxWidth().background(c.deck, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).navigationBarsPadding().padding(start = Pocket.margin, end = 14.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                BasicTextField(
                    draft, { draft = it }, Modifier.weight(1f).focusRequester(field).semantics { contentDescription = "Your question" }, textStyle = Type.body.copy(color = c.ink), cursorBrush = SolidColor(c.action), maxLines = 6,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences),
                    decorationBox = { inner ->
                        Box(Modifier.heightIn(min = 52.dp).padding(vertical = 14.dp), contentAlignment = Alignment.CenterStart) {
                            if (draft.text.isEmpty()) Text("Ask a question", style = Type.body, color = c.quiet)
                            inner()
                        }
                    },
                )
                Box(Modifier.padding(start = 12.dp)) {
                    if (state.running) {
                        Key("Stop", actions::stop) { Icon(Icons.Stop, null, tint = c.ink) }
                    } else {
                        Key("Send", { if (ready) { actions.ask(draft.text.trim()); draft = TextFieldValue() } }, strong = ready, enabled = ready) {
                            Icon(Icons.Send, null, tint = if (ready) c.onAction else c.quiet)
                        }
                    }
                }
            }
        }
    }
}

private val SUGGESTIONS = listOf("What was decided?", "What did I promise to do?", "What stayed open?")

@Composable
private fun BubbleView(b: Bubble, actions: AskActions) {
    val c = Pocket.colors
    if (b.fromUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Spacer(Modifier.size(48.dp, 1.dp))
            Text(b.text, Modifier.widthIn(max = 480.dp).background(c.tint, RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).padding(horizontal = 16.dp, vertical = 11.dp), style = Type.body, color = c.ink)
        }
        return
    }
    val parts = remember(b.text, b.cites, b.streaming) { Citations.parse(b.text, b.cites.keys, b.streaming) }
    val several = b.cites.values.map { it.recordingId }.distinct().size > 1
    val text = buildAnnotatedString {
        parts.forEach { part ->
            when (part) {
                is Citations.Part.Text -> append(part.text.replace("**", ""))
                is Citations.Part.Reference -> b.cites[part.passageId]?.let { cite ->
                    append(' ')
                    withLink(LinkAnnotation.Clickable(part.passageId, TextLinkStyles(SpanStyle(color = c.action, fontWeight = FontWeight.Medium, background = c.tint))) { actions.open(cite) }) {
                        append("\u00a0" + (if (several && cite.title != null) cite.title.take(18).trim().replace(' ', '\u00a0') + "\u00a0" else "") + Clock.short(cite.timeMs) + "\u00a0")
                    }
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().semantics { if (!b.streaming) liveRegion = LiveRegionMode.Polite }) {
        if (b.streaming && b.text.isBlank()) Text("Claude is reading…", style = Type.body, color = c.quiet)
        else SelectionContainer { Text(text, style = Type.body, color = c.ink) }
        if (b.interrupted) Text("The answer was cut short.", Modifier.padding(top = 6.dp), style = Type.meta, color = c.amber)
    }
}

@Composable
private fun Setup(actions: AskActions, modifier: Modifier) {
    val c = Pocket.colors
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 28.dp)) {
        Column(Modifier.padding(horizontal = Pocket.margin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Ask Claude about what was said", style = Type.heading, color = c.ink)
            Text(
                "This is the one part of the app that uses the internet. When you ask, the transcript goes to Anthropic, never the audio. You need your own Anthropic key, and Anthropic charges you for what you use: usually a few cents per question.",
                style = Type.body, color = c.ink,
            )
            Text("Everything else keeps working without it.", style = Type.body, color = c.quiet)
        }
        ButtonColumn(Modifier.padding(top = 28.dp, bottom = 24.dp)) { PrimaryButton("Add a key", actions::settings, Modifier.fillMaxWidth()) }
    }
}

/** Shown before the first request of a chat, and before every summary. */
@Composable
fun ConsentSheet(what: List<String>, note: String?, cost: String, preview: String, action: String, onSend: () -> Unit, onCancel: () -> Unit) {
    val c = Pocket.colors
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        Column(Modifier.padding(horizontal = Pocket.margin), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("This goes to Anthropic, over the internet:", style = Type.body, color = c.ink)
            what.forEach { line ->
                Row {
                    Box(Modifier.padding(top = 9.dp).size(6.dp).background(c.action, RoundedCornerShape(3.dp)))
                    Text(line, Modifier.padding(start = 12.dp), style = Type.body, color = c.ink)
                }
            }
            Text("Not sent: audio, your notes, tasks and other recordings.", style = Type.body, color = c.quiet)
            if (note != null) Text(note, style = Type.body, color = c.quiet)
            Text(cost, style = Type.body, color = c.quiet)
        }
        QuietButton(if (open) "Hide the exact text" else "See the exact text", { open = !open }, Modifier.padding(horizontal = 8.dp))
        if (open) {
            SelectionContainer {
                Text(
                    if (preview.length > PREVIEW) preview.take(PREVIEW) + "\n…" else preview,
                    Modifier.padding(horizontal = Pocket.margin).fillMaxWidth().background(c.deck, RoundedCornerShape(16.dp)).padding(16.dp), style = Type.meta.copy(fontFamily = FontFamily.Monospace), color = c.ink,
                )
            }
        }
        ButtonColumn(Modifier.padding(top = 16.dp)) {
            PrimaryButton(action, onSend, Modifier.fillMaxWidth())
            SecondaryButton("Not now", onCancel, Modifier.fillMaxWidth())
        }
    }
}

private const val PREVIEW = 20_000
