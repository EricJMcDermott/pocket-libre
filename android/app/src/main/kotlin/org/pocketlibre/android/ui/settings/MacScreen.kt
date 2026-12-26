package org.pocketlibre.android.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.ui.common.ButtonColumn
import org.pocketlibre.android.ui.common.LineField
import org.pocketlibre.android.ui.common.LinkRow
import org.pocketlibre.android.ui.common.Notice
import org.pocketlibre.android.ui.common.PrimaryButton
import org.pocketlibre.android.ui.common.QuietButton
import org.pocketlibre.android.ui.common.ScreenTitle
import org.pocketlibre.android.ui.common.SecondaryButton
import org.pocketlibre.android.ui.common.SectionLabel
import org.pocketlibre.android.ui.common.Sheet
import org.pocketlibre.android.ui.common.ToggleRow
import org.pocketlibre.android.ui.common.TopBar
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.sync.HubLlm

enum class MacStep { INTRO, SCAN, TYPE, WAITING, PAIRED }

@Immutable
data class MacView(
    val step: MacStep = MacStep.INTRO,
    val state: MacState = MacState.UNPAIRED,
    val name: String = "",
    val status: String = "",
    val pending: Int = 0,
    val audio: Boolean = false,
    val conflicts: Int = 0,
    val problem: String? = null,
    /** The model on the Mac; null as long as nothing is known about it. */
    val llm: HubLlm? = null,
    val auto: Boolean = false,
    /** New recordings that still wait for a summary from the Mac. */
    val queued: Int = 0,
)

interface MacActions {
    fun back() {}
    fun scan() {}
    fun type() {}
    fun scanned(text: String): Boolean = false
    fun connect(address: String, code: String) {}
    fun cancel() {}
    fun setAudio(on: Boolean) {}
    fun setAuto(on: Boolean) {}
    fun unpair() {}
    fun conflicts() {}
    fun dismiss() {}
    /** With [offline], the line also sets up the model that writes summaries. */
    fun sendCommand(offline: Boolean = false) {}
}

const val INSTALL_COMMAND = "curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/claude/confident-turing-v42gpu/desktop/install.sh | bash"

@Composable
fun MacScreen(state: MacView, actions: MacActions, camera: @Composable (Modifier, (String) -> Unit) -> Unit) {
    val c = Pocket.colors
    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(actions::back)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            when (state.step) {
                MacStep.INTRO -> Intro(state, actions)
                MacStep.SCAN -> {
                    ScreenTitle("Point at the code")
                    Text("It's on your Mac's screen, under “Connect a phone”.", Modifier.padding(horizontal = Pocket.margin, vertical = 8.dp), style = Type.body, color = c.quiet)
                    var wrong by remember { mutableStateOf(false) }
                    Box(Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp))) {
                        camera(Modifier.fillMaxSize()) { if (!actions.scanned(it)) wrong = true }
                    }
                    if (wrong) Text("That's a different kind of code. Look for the one in Pochette on your Mac.", Modifier.padding(horizontal = Pocket.margin), style = Type.meta, color = c.amber)
                    ButtonColumn(Modifier.padding(vertical = 16.dp)) { SecondaryButton("Type it in instead", actions::type, Modifier.fillMaxWidth()) }
                }
                MacStep.TYPE -> Manual(state, actions)
                MacStep.WAITING -> {
                    ScreenTitle("Now look at your Mac")
                    Text("It asks whether this phone may connect. Click “Allow” there.", Modifier.padding(horizontal = Pocket.margin, vertical = 8.dp), style = Type.body, color = c.ink)
                    ButtonColumn(Modifier.padding(top = 24.dp)) { SecondaryButton("Cancel", actions::cancel, Modifier.fillMaxWidth()) }
                }
                MacStep.PAIRED -> Paired(state, actions)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Problem(state: MacView, actions: MacActions) {
    if (state.problem != null) Notice(state.problem, Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), onDismiss = actions::dismiss)
}

@Composable
private fun Intro(state: MacView, actions: MacActions) {
    val c = Pocket.colors
    ScreenTitle("Your Mac")
    Text(
        "Read and edit your notes on a bigger screen. Phone and Mac talk directly over your own WiFi. There's no account and nothing goes through the internet.",
        Modifier.padding(horizontal = Pocket.margin).padding(top = 8.dp), style = Type.body, color = c.ink,
    )
    Problem(state, actions)
    SectionLabel("On your Mac")
    Text("Pochette is installed with one line. Send it to yourself, then paste it into Terminal on the Mac.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
    LinkRow("Send the line to my Mac", { actions.sendCommand() })
    Text("It opens in your browser. Click “Connect a phone” there and a code appears.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
    SectionLabel("On this phone")
    ButtonColumn(Modifier.padding(top = 4.dp)) {
        PrimaryButton("Scan the code", actions::scan, Modifier.fillMaxWidth())
        SecondaryButton("Type it in instead", actions::type, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Manual(state: MacView, actions: MacActions) {
    val c = Pocket.colors
    var address by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    ScreenTitle("Type in the code")
    Text("You'll find both on your Mac, next to the picture.", Modifier.padding(horizontal = Pocket.margin, vertical = 8.dp), style = Type.body, color = c.quiet)
    Problem(state, actions)
    Column(Modifier.padding(horizontal = Pocket.margin)) {
        LineField(address, { address = it }, placeholder = "Address, like 192.168.1.20:8790", label = "Address", options = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
        LineField(
            code, { code = it.uppercase() }, Modifier.padding(top = 8.dp), "Code, like ABCD-EFGH-JKLM", "Code", Type.body.copy(fontFamily = FontFamily.Monospace),
            options = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { actions.connect(address, code) }),
        )
    }
    ButtonColumn(Modifier.padding(top = 24.dp)) {
        PrimaryButton("Connect", { actions.connect(address, code) }, Modifier.fillMaxWidth(), enabled = address.isNotBlank() && code.isNotBlank())
        SecondaryButton("Scan instead", actions::scan, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Paired(state: MacView, actions: MacActions) {
    val c = Pocket.colors
    var ending by remember { mutableStateOf(false) }
    ScreenTitle(state.name)
    Text(state.status, Modifier.padding(horizontal = Pocket.margin).padding(top = 4.dp), style = Type.body, color = if (state.state == MacState.CONNECTED) c.action else c.quiet)
    if (state.pending > 0) Text(if (state.pending == 1) "1 change waiting" else "${state.pending} changes waiting", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.quiet)
    Problem(state, actions)
    if (state.conflicts > 0) {
        Notice(
            if (state.conflicts == 1) "One thing was changed on both sides at the same time." else "${state.conflicts} things were changed on both sides at the same time.",
            Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), "Choose what to keep", onAction = actions::conflicts,
        )
    }
    SectionLabel("What goes to your Mac")
    Text("Titles, transcripts, speaker names, notes, marked moments, tasks and summaries, whenever both are open on the same WiFi. Your Anthropic key and the key to your Pocket never leave this phone.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
    ToggleRow("The audio too", state.audio, actions::setAudio, Modifier.padding(top = 8.dp), detail = "Also gives you a second copy of your recordings")
    // A Mac that is there and says nothing about it has an older Pochette.
    if (state.llm != null || state.auto || state.state != MacState.CONNECTED) Offline(state, actions)
    LinkRow("Disconnect from this Mac", { ending = true }, color = c.danger, chevron = false)
    if (ending) Sheet({ ending = false }, "Disconnect ${state.name}?") {
        Text("What's already on your Mac stays there, and everything here stays here. They just stop talking to each other.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
        ButtonColumn(Modifier.padding(top = 20.dp)) {
            PrimaryButton("Stay connected", { ending = false }, Modifier.fillMaxWidth())
            QuietButton("Disconnect", { ending = false; actions.unpair() }, Modifier.fillMaxWidth(), color = c.danger)
        }
    }
}

@Composable
private fun Offline(state: MacView, actions: MacActions) {
    val c = Pocket.colors
    val llm = state.llm
    SectionLabel("Summaries on your Mac")
    if (llm == null) {
        Text("If the model is set up there, your Mac writes summaries and to-dos, and nothing goes to the internet.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
    } else if (llm.installed) {
        Text("${llm.model ?: "A model on your Mac"} writes summaries and to-dos there, and nothing goes to the internet. Open a recording and tap “Summarise on your Mac”, or let it happen by itself.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
        if (llm.problem != null) Notice("Last time: ${llm.problem}", Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp))
    } else {
        Text("Your Mac can write summaries and to-dos itself, without the internet. It needs 16 GB of memory and about 13 GB of free disk space.", Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = c.ink)
        LinkRow("Send the setup line to my Mac", { actions.sendCommand(offline = true) })
    }
    if (llm?.installed != false || state.auto) ToggleRow(
        "Summarise every new recording", state.auto, actions::setAuto, Modifier.padding(top = 8.dp),
        detail = when {
            state.auto && state.queued == 1 -> "1 recording is waiting for your Mac"
            state.auto && state.queued > 1 -> "${state.queued} recordings are waiting for your Mac"
            else -> "Once it's transcribed. If your Mac isn't there, it happens when both are open again"
        },
    )
}
