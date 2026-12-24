package org.pocketlibre.android.ui.recorder

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.recorder.Found
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.Hairline
import org.pocketlibre.android.ui.common.LinkRow
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.ProgressLine
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.RecorderDrawing
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.SectionLabel
import org.pocketlibre.android.ui.common.Sheet
import org.pocketlibre.android.ui.common.ToggleRow
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type

enum class Step { START, SEARCHING, CONNECTING, PROBLEM, PAIRED }

@Immutable
data class RecorderView(
    val step: Step = Step.START,
    val found: List<Found> = emptyList(),
    /** Searching for a while without a result. */
    val slow: Boolean = false,
    val problem: Words.Problem? = null,
    /** This one belongs to another app; the way out is a reset by hand. */
    val locked: Boolean = false,

    val name: String = "",
    val status: String = "",
    val progress: Float? = null,
    val busy: Boolean = false,
    val battery: Int? = null,
    val free: String? = null,
    val firmware: String? = null,
    val lastSync: String? = null,
    val fastPossible: Boolean = false,
    val missing: Int = 0,
    val removed: Int = 0,
    val fetchOnOpen: Boolean = true,
    val fetchInBackground: Boolean = false,
)

interface RecorderActions {
    fun back() {}
    fun search() {}
    fun stopSearch() {}
    fun connect(found: Found) {}
    fun fix() {}
    fun dismiss() {}
    fun sync() {}
    fun fast() {}
    fun cancel() {}
    fun fetchRemoved() {}
    fun setFetchOnOpen(on: Boolean) {}
    fun setFetchInBackground(on: Boolean) {}
    fun forget() {}
    fun tidy() {}
}

@Composable
fun RecorderScreen(state: RecorderView, actions: RecorderActions) {
    Column(Modifier.fillMaxSize()) {
        TopBar(actions::back)
        val still = Pocket.still
        AnimatedContent(state, contentKey = { it.step }, transitionSpec = { fadeIn(tween(if (still) 0 else 220)) togetherWith fadeOut(tween(if (still) 0 else 120)) }, label = "step") { s ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                when (s.step) {
                    Step.START -> Start(actions)
                    Step.SEARCHING -> Searching(s, actions)
                    Step.CONNECTING -> Connecting(s, actions)
                    Step.PROBLEM -> Problem(s, actions)
                    Step.PAIRED -> Paired(s, actions)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.Lead(title: String, text: String, light: androidx.compose.ui.graphics.Color? = null, searching: Boolean = false) {
    val c = Pocket.colors
    Spacer(Modifier.height(12.dp))
    RecorderDrawing(light = light, searching = searching)
    Text(title, Modifier.padding(horizontal = 32.dp).padding(top = 28.dp), style = Type.heading, color = c.ink, textAlign = TextAlign.Center)
    Text(text, Modifier.padding(horizontal = 32.dp).padding(top = 8.dp), style = Type.body, color = c.quiet, textAlign = TextAlign.Center)
}

@Composable
private fun ColumnScope.Start(actions: RecorderActions) {
    Lead("Connect your Pocket", "Press its button once to wake it, and keep it next to this phone.")
    ButtonColumn(Modifier.padding(top = 32.dp)) { PrimaryButton("Look for my Pocket", actions::search, Modifier.fillMaxWidth()) }
    Text(
        "No account needed. Used it with another app before? Then it has to be reset first. We'll tell you if that's the case, and nothing happens to your recordings without you.",
        Modifier.padding(horizontal = 32.dp, vertical = 20.dp), style = Type.meta, color = Pocket.colors.quiet, textAlign = TextAlign.Center,
    )
}

@Composable
private fun ColumnScope.Searching(s: RecorderView, actions: RecorderActions) {
    if (s.found.isEmpty()) {
        Lead("Looking for your Pocket", if (s.slow) "Still nothing. Press the button on your Pocket again. If the official Pocket app is open on any phone, close it." else "Keep it close. This usually takes a few seconds.", searching = true)
        ButtonColumn(Modifier.padding(vertical = 32.dp)) { SecondaryButton("Stop", actions::stopSearch, Modifier.fillMaxWidth()) }
    } else {
        Lead(if (s.found.size == 1) "Is this yours?" else "Which one is yours?", if (s.found.size == 1) "Found one nearby." else "The closest one is at the top.")
        Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
            s.found.forEachIndexed { i, f ->
                if (s.found.size == 1) {
                    ButtonColumn {
                        PrimaryButton("Connect ${f.name}", { actions.connect(f) }, Modifier.fillMaxWidth())
                        SecondaryButton("Not this one", actions::stopSearch, Modifier.fillMaxWidth())
                    }
                } else {
                    LinkRow(f.name, { actions.connect(f) }, detail = if (i == 0) "Closest" else null, value = null)
                    Hairline(Modifier.padding(horizontal = Pocket.margin))
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ColumnScope.Connecting(s: RecorderView, actions: RecorderActions) {
    Lead("Connecting", "Keep your Pocket close. It may blink and drop out once; that's part of it.", searching = true)
    ButtonColumn(Modifier.padding(vertical = 32.dp)) { SecondaryButton("Stop", actions::cancel, Modifier.fillMaxWidth()) }
}

@Composable
private fun ColumnScope.Problem(s: RecorderView, actions: RecorderActions) {
    val p = s.problem ?: return
    var reset by remember { mutableStateOf(false) }
    Lead(p.title, p.text, light = Pocket.colors.amber)
    ButtonColumn(Modifier.padding(vertical = 32.dp)) {
        if (s.locked) PrimaryButton("How to set it up again", { reset = true }, Modifier.fillMaxWidth())
        else if (p.action != null) PrimaryButton(p.action, actions::fix, Modifier.fillMaxWidth())
        SecondaryButton(if (s.locked) "Leave it as it is" else "Back", actions::dismiss, Modifier.fillMaxWidth())
    }
    if (reset) Sheet({ reset = false }, "Set up your Pocket again") { ResetGuide { reset = false; actions.search() } }
}

@Composable
fun ResetGuide(onDone: () -> Unit) {
    val c = Pocket.colors
    Column {
        Notice(
            "Resetting can erase recordings that are still on your Pocket. First fetch them with the app you've used so far. Afterwards that app is locked out until you reset again.",
            Modifier.padding(horizontal = Pocket.margin).padding(bottom = 12.dp),
        )
        listOf(
            "Press the side button three times quickly. The light blinks red.",
            "Now hold the side button until the red blinking stops.",
            "The light pulses blue. Your Pocket is ready for this phone.",
        ).forEachIndexed { i, text ->
            Row(Modifier.fillMaxWidth().padding(horizontal = Pocket.margin, vertical = 10.dp)) {
                Text("${i + 1}", Modifier.padding(end = 16.dp), style = Type.title, color = c.action)
                Text(text, style = Type.body, color = c.ink)
            }
        }
        Text("This app can't do it for you, on purpose: only you can reset your Pocket.", Modifier.padding(horizontal = Pocket.margin, vertical = 8.dp), style = Type.meta, color = c.quiet)
        ButtonColumn(Modifier.padding(top = 12.dp)) { PrimaryButton("The light pulses blue", onDone, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun ColumnScope.Paired(s: RecorderView, actions: RecorderActions) {
    val c = Pocket.colors
    var forgetting by remember { mutableStateOf(false) }
    Spacer(Modifier.height(4.dp))
    RecorderDrawing(height = 168.dp, searching = s.busy, light = if (s.problem != null) c.amber else null)
    Text(s.name, Modifier.padding(horizontal = Pocket.margin).padding(top = 20.dp), style = Type.heading, color = c.ink, textAlign = TextAlign.Center)
    Text(s.status, Modifier.padding(horizontal = Pocket.margin).padding(top = 4.dp), style = Type.body, color = if (s.busy) c.action else c.quiet, textAlign = TextAlign.Center)
    if (s.busy) ProgressLine(s.progress, Modifier.padding(horizontal = 48.dp).padding(top = 16.dp))
    if (s.problem != null) {
        Notice("${s.problem.title}. ${s.problem.text}", Modifier.padding(horizontal = Pocket.margin).padding(top = 20.dp), s.problem.action, onAction = actions::fix, onDismiss = actions::dismiss)
    }
    ButtonColumn(Modifier.padding(top = 24.dp)) {
        if (s.busy) SecondaryButton("Stop", actions::cancel, Modifier.fillMaxWidth())
        else PrimaryButton("Fetch recordings", actions::sync, Modifier.fillMaxWidth())
        if (s.fastPossible && !s.busy) {
            SecondaryButton("Fast transfer over WiFi", actions::fast, Modifier.fillMaxWidth())
            Text("Good for long recordings. Your phone joins the Pocket's own WiFi for a moment; Android asks you first. It uses more of the Pocket's battery.", style = Type.meta, color = c.quiet)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = Pocket.margin).padding(top = 28.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Fact("Battery", s.battery?.let { "$it%" } ?: "–", s.battery != null && s.battery <= 15)
        Fact("Free space", s.free ?: "–", false)
        Fact("Last fetched", s.lastSync ?: "Never", false)
    }
    Column(Modifier.fillMaxWidth()) {
        SectionLabel("Fetching")
        ToggleRow("When I open the app", s.fetchOnOpen, actions::setFetchOnOpen)
        ToggleRow("In the background too", s.fetchInBackground, actions::setFetchInBackground, detail = "Uses some battery and shows a notification")
        if (s.removed > 0) LinkRow("Fetch deleted recordings again", actions::fetchRemoved, detail = "${Words.count(s.removed, "recording")} you deleted here may still be on your Pocket", chevron = false)
        SectionLabel("This Pocket")
        LinkRow("Free up space", actions::tidy, detail = "Choose recordings to delete from your Pocket")
        LinkRow("Disconnect from this phone", { forgetting = true }, color = c.danger, chevron = false)
        if (s.firmware != null) Text("Firmware ${s.firmware}", Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), style = Type.meta, color = c.quiet)
    }
    Spacer(Modifier.height(24.dp))
    if (forgetting) Sheet({ forgetting = false }, "Disconnect ${s.name}?") {
        Text(
            "This phone throws away its key. Your recordings here stay, and so do the ones on your Pocket. But to connect it again, to this or any other phone, you'll have to reset it, and that can erase what's on it.",
            Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink,
        )
        ButtonColumn(Modifier.padding(top = 20.dp)) {
            PrimaryButton("Stay connected", { forgetting = false }, Modifier.fillMaxWidth())
            QuietButton("Disconnect", { forgetting = false; actions.forget() }, Modifier.fillMaxWidth(), color = c.danger)
        }
    }
}

@Composable
private fun Fact(label: String, value: String, attention: Boolean) {
    val c = Pocket.colors
    Column {
        Text(label, style = Type.meta, color = c.quiet)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(value, style = Type.title, color = if (attention) c.amber else c.ink)
            if (attention) Box(Modifier.padding(start = 6.dp).size(7.dp).background(c.amber, CircleShape))
        }
    }
}
