package org.pocketlibre.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.pocketlibre.android.data.ConflictRow
import org.pocketlibre.android.data.Settings
import org.pocketlibre.android.desktop.MacState
import org.pocketlibre.android.playback.PlaybackState
import org.pocketlibre.android.recorder.Found
import org.pocketlibre.android.recorder.Trouble
import org.pocketlibre.android.ui.ask.AskActions
import org.pocketlibre.android.ui.ask.AskScreen
import org.pocketlibre.android.ui.ask.AskState
import org.pocketlibre.android.ui.ask.ConsentSheet
import org.pocketlibre.android.ui.common.BottomBar
import org.pocketlibre.android.ui.common.MiniPlayer
import org.pocketlibre.android.ui.common.SheetBody
import org.pocketlibre.android.ui.common.TagSheet
import org.pocketlibre.android.ui.common.Words
import org.pocketlibre.android.ui.detail.AgainChoice
import org.pocketlibre.android.ui.detail.ConflictSheet
import org.pocketlibre.android.ui.detail.DeleteSheet
import org.pocketlibre.android.ui.detail.DetailActions
import org.pocketlibre.android.ui.detail.DetailScreen
import org.pocketlibre.android.ui.detail.DetailState
import org.pocketlibre.android.ui.detail.ExportSheet
import org.pocketlibre.android.ui.detail.LineChoices
import org.pocketlibre.android.ui.detail.LineSheet
import org.pocketlibre.android.ui.detail.lineActions
import org.pocketlibre.android.ui.detail.VoiceSheet
import org.pocketlibre.android.ui.detail.Work
import org.pocketlibre.android.ui.library.LibraryActions
import org.pocketlibre.android.ui.library.LibraryScreen
import org.pocketlibre.android.ui.library.LibraryState
import org.pocketlibre.android.ui.library.WelcomeScreen
import org.pocketlibre.android.ui.recorder.ConfirmOnPocket
import org.pocketlibre.android.ui.recorder.OnPocketActions
import org.pocketlibre.android.ui.recorder.OnPocketScreen
import org.pocketlibre.android.ui.recorder.RecorderActions
import org.pocketlibre.android.ui.recorder.RecorderScreen
import org.pocketlibre.android.ui.recorder.RecorderView
import org.pocketlibre.android.ui.recorder.ResetGuide
import org.pocketlibre.android.ui.recorder.Step
import org.pocketlibre.android.ui.search.SearchActions
import org.pocketlibre.android.ui.search.SearchScreen
import org.pocketlibre.android.ui.search.SearchState
import org.pocketlibre.android.ui.settings.ClaudeScreen
import org.pocketlibre.android.ui.settings.MacActions
import org.pocketlibre.android.ui.settings.MacScreen
import org.pocketlibre.android.ui.settings.MacStep
import org.pocketlibre.android.ui.settings.MacView
import org.pocketlibre.android.ui.settings.ModelSheet
import org.pocketlibre.android.ui.settings.SettingsActions
import org.pocketlibre.android.ui.settings.SettingsScreen
import org.pocketlibre.android.ui.settings.SettingsView
import org.pocketlibre.android.ui.tasks.TaskActions
import org.pocketlibre.android.ui.tasks.TasksScreen
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.PocketTheme
import org.pocketlibre.core.sync.HubLlm
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.ParameterizedRobolectricTestRunner.Parameters
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode

/** Draws every screen with invented content, at two widths, light and dark, and once with very large type. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest(private val name: String, private val qualifiers: String, private val dark: Boolean, private val fontScale: Float) {
    @get:Rule val rule = createComposeRule()

    companion object {
        @JvmStatic @Parameters(name = "{0}")
        fun looks() = listOf(
            arrayOf("pixel-light", "w411dp-h914dp-420dpi", false, 1f),
            arrayOf("pixel-dark", "w411dp-h914dp-420dpi", true, 1f),
            arrayOf("compact-light", "w360dp-h720dp-320dpi", false, 1f),
            arrayOf("compact-dark", "w360dp-h720dp-320dpi", true, 1f),
            arrayOf("large-type", "w412dp-h915dp-320dpi", false, 2f),
        )
    }

    private val still = mutableStateOf(PlaybackState("1", "Kitchen plans with Marta", true, 52_000, 1_931_000))

    private fun shot(screen: String, act: (() -> Unit)? = null, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) qualifiers.replaceAfterLast("-", "night-" + qualifiers.substringAfterLast("-")) else qualifiers)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                PocketTheme(dark) { Box(Modifier.fillMaxSize().background(Pocket.colors.paper)) { content() } }
            }
        }
        rule.mainClock.advanceTimeBy(1_500)
        if (act != null) {
            rule.mainClock.autoAdvance = true
            act()
            rule.waitForIdle()
            rule.mainClock.autoAdvance = false
        }
        rule.mainClock.advanceTimeBy(1_500)
        rule.onRoot().captureRoboImage("build/screens/$name/$screen.png")
    }

    private fun sheet(name: String, title: String, content: @Composable () -> Unit) = shot(name) {
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.35f)), Alignment.BottomCenter) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Pocket.colors.paper).padding(top = 28.dp)) { SheetBody(title) { content() } }
        }
    }

    @Test fun welcome() = shot("01-welcome") { WelcomeScreen({}, {}, {}) }

    @Test fun library() = shot("02-library") {
        Column {
            LibraryScreen(Samples.library, object : LibraryActions {}, Modifier.weight(1f))
            MiniPlayer(still.value.copy(title = "Gespräch mit der Gärtnerei"), {}, {}, {})
            BottomBar(false, {}, {})
        }
    }

    @Test fun fetching() = shot("03-library-fetching") { Column { LibraryScreen(Samples.fetching, object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) } }
    @Test fun empty() = shot("04-library-empty") { Column { LibraryScreen(LibraryState(), object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) } }
    @Test fun trouble() = shot("05-library-trouble") {
        val p = Words.trouble(Trouble.INTERRUPTED)
        Column { LibraryScreen(Samples.library.copy(problem = "${p.title}. ${p.text}", problemAction = p.action, attention = true), object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) }
    }
    @Test fun selecting() = shot("06-library-selecting") { LibraryScreen(Samples.library.copy(selection = setOf("1", "3")), object : LibraryActions {}) }

    @Test fun filtered() = shot("07-library-filtered") {
        Column { LibraryScreen(Samples.filtered, object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) }
    }
    @Test fun filteredNothing() = shot("08-library-filtered-nothing") {
        Column { LibraryScreen(Samples.filtered.copy(groups = emptyList()), object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) }
    }

    @Test fun languages() = shot("08-library-languages") { Column { LibraryScreen(Samples.mixed, object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) } }
    @Test fun oneLanguage() = shot("08-library-languages-german") { Column { LibraryScreen(Samples.german, object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) } }
    @Test fun noneInGerman() = shot("08-library-languages-nothing") {
        Column { LibraryScreen(Samples.german.copy(groups = emptyList(), tags = Samples.tags.map { it.copy(on = it.id == "work") }), object : LibraryActions {}, Modifier.weight(1f)); BottomBar(false, {}, {}) }
    }

    private val stopped = mutableStateOf(PlaybackState())
    @Test fun transcript() = shot("10-transcript") { DetailScreen(Samples.detail.copy(startOnNotes = false), still, Samples.peaks, object : DetailActions {}) }
    @Test fun finding() = shot("16-find", {
        rule.onNodeWithContentDescription("Find in this transcript").performClick()
        rule.onNodeWithContentDescription("Find in this transcript").performTextInput("brass")
        rule.onNodeWithContentDescription("Next").performClick()
    }) {
        DetailScreen(Samples.detail.copy(startOnNotes = false), still, Samples.peaks, object : DetailActions {})
    }
    @Test fun findingFarDown() = shot("18-find-far", {
        rule.onNodeWithContentDescription("Find in this transcript").performClick()
        rule.onNodeWithContentDescription("Find in this transcript").performTextInput("canal")
    }) { DetailScreen(Samples.long, stopped, Samples.peaks, object : DetailActions {}) }
    @Test fun solo() = shot("17-one-voice") { DetailScreen(Samples.solo, still, Samples.peaks, object : DetailActions {}) }
    @Test fun notes() = shot("11-notes-with-own-notes") { DetailScreen(Samples.detail, still, Samples.peaks, object : DetailActions {}) }
    @Test fun summary() = shot("12-summary") { DetailScreen(Samples.summarized.copy(note = ""), still, Samples.peaks, object : DetailActions {}) }
    @Test fun notesFresh() = shot("11-notes-before-summary") { DetailScreen(Samples.detail.copy(tasks = emptyList(), marks = emptyList(), note = ""), still, Samples.peaks, object : DetailActions {}) }
    @Test fun notesReading() = shot("12-summary-being-written") { DetailScreen(Samples.detail.copy(tasks = emptyList(), marks = emptyList(), note = "", summarizing = 0 to 1), still, Samples.peaks, object : DetailActions {}) }
    @Test fun notesFreshWithMac() = shot("11-notes-before-summary-mac") { DetailScreen(Samples.detail.copy(tasks = emptyList(), marks = emptyList(), note = "", macReady = true), still, Samples.peaks, object : DetailActions {}) }
    @Test fun notesOnMac() = shot("12-summary-being-written-mac") { DetailScreen(Samples.detail.copy(tasks = emptyList(), marks = emptyList(), note = "", local = true, macReady = true, onMac = "Your Mac has one more to finish first"), still, Samples.peaks, object : DetailActions {}) }
    @Test fun notesMacProblem() = shot("12-summary-mac-problem") { DetailScreen(Samples.detail.copy(tasks = emptyList(), marks = emptyList(), note = "", macReady = true, macProblem = "The offline model was stopped on the Mac."), still, Samples.peaks, object : DetailActions {}) }
    @Test fun summaryByMac() = shot("12-summary-mac") { DetailScreen(Samples.summarized.copy(note = "", macReady = true, summary = Samples.summarized.summary!!.copy(points = emptyList(), onMac = true)), still, Samples.peaks, object : DetailActions {}) }
    @Test fun againSheet() = sheet("13-write-again", "Write again") { AgainChoice({}, {}) }
    @Test fun notesBelow() = shot("12-summary-further-down", { rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performScrollToIndex(12) }) { DetailScreen(Samples.summarized, still, Samples.peaks, object : DetailActions {}) }
    @Test fun notesLocal() = shot("14-notes-never-to-claude") { DetailScreen(Samples.detail.copy(tasks = emptyList(), marks = emptyList(), note = "", local = true), still, Samples.peaks, object : DetailActions {}) }
    @Test fun working() = shot("13-working") {
        DetailScreen(DetailState("2", "Tuesday 11:05", "22 December 2026, 11:05 · 8 min", 480_000, work = Work("j", "Transcribing", 0.42f)), stopped, Samples.peaks, object : DetailActions {})
    }
    @Test fun audioOnly() = shot("14-audio-only") { DetailScreen(DetailState("2", "Tuesday 11:05", "22 December 2026, 11:05 · 8 min", 480_000), stopped, Samples.peaks, object : DetailActions {}) }
    @Test fun failed() = shot("15-failed") {
        DetailScreen(DetailState("2", "Tuesday 11:05", "22 December 2026, 11:05 · 8 min", 480_000, work = Work("j", "This didn't work. The recording itself is safe.", null, failed = true)), stopped, Samples.peaks, object : DetailActions {})
    }

    @Test fun transcriptScrolled() = shot("10-transcript-scrolled", { rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performScrollToIndex(3) }) {
        DetailScreen(Samples.detail.copy(startOnNotes = false), stopped, Samples.peaks, object : DetailActions {})
    }
    /** Wherever a finger leaves the page, not only where the app itself puts it. */
    @Test fun transcriptAnywhere() = shot("10-transcript-stopped-anywhere", { drag(212) }) { DetailScreen(Samples.detail.copy(startOnNotes = false), stopped, Samples.peaks, object : DetailActions {}) }
    @Test fun notesAnywhere() = shot("12-summary-stopped-anywhere", { drag(236) }) { DetailScreen(Samples.summarized, stopped, Samples.peaks, object : DetailActions {}) }
    private fun drag(dp: Int) = rule.onNode(androidx.compose.ui.test.hasScrollToIndexAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, dp * RuntimeEnvironment.getApplication().resources.displayMetrics.density) }
    @Test fun following() = shot("10-transcript-following") {
        DetailScreen(Samples.detail.copy(startOnNotes = false), remember { mutableStateOf(PlaybackState("1", "Kitchen plans with Marta", true, 84_000, 1_931_000)) }, Samples.peaks, object : DetailActions {})
    }
    @Test fun choices() = sheet("19-line-choices", "0:48") { LineChoices(Samples.paragraphs[2].lines[0], lineActions(Samples.paragraphs[2].lines[0], false, object : DetailActions {})) }
    @Test fun askQuoting() = shot("41-ask-quoting") { AskScreen(AskState(about = "About “Kitchen plans with Marta”"), object : AskActions {}, quote = Samples.paragraphs[2].lines[1].text) }

    @Test fun lineSheet() = sheet("20-correct", "Correct this line") { LineSheet(Samples.paragraphs[1].lines[2], Samples.voices, {}) { _, _, _ -> } }
    @Test fun voiceSheet() = sheet("21-speaker", "Who is this?") { VoiceSheet(Samples.voices[1], Samples.voices.take(1), {}, {}) }
    @Test fun exportSheet() = sheet("22-export", "Export") { ExportSheet(true, false, "31 MB", {}, {}) }
    @Test fun deleteSheet() = sheet("23-delete", "Delete this recording?") { DeleteSheet(1, true, "Marta's MacBook", { _, _ -> }, {}) }
    @Test fun deleteSheetPocket() = sheet("23-delete-on-pocket-too", "Delete this recording?") { DeleteSheet(1, true, null, { _, _ -> }, {}) }
    @Test fun conflictSheet() = sheet("24-conflict", "Which version do you want?") {
        ConflictSheet(listOf(ConflictRow("recording", "1", "note", "1", "Fitting in the week of the 14th.", "Fitting after the 14th, call first.", true, 3)), "Marta's MacBook") { _, _ -> }
    }

    @Test fun tagSheet() = sheet("25-tags", "Tags") { TagSheet(Samples.tags.map { it.copy(on = it.id != "work") }, {}, {}) }

    @Test fun tasks() = shot("30-tasks") {
        Column {
            Box(Modifier.weight(1f)) {
                TasksScreen(Samples.tasks.map { it.copy(source = "Kitchen plans with Marta · 1:28") } + org.pocketlibre.android.ui.tasks.TaskItem("t3", "Buy a birthday card", false, null, null, null), object : TaskActions {})
            }
            BottomBar(true, {}, {})
        }
    }
    @Test fun search() = shot("31-search") { SearchScreen(Samples.found, object : SearchActions {}, focus = false) }
    @Test fun searchNothing() = shot("32-search-nothing") { SearchScreen(SearchState("zebra", emptyList()), object : SearchActions {}, focus = false) }

    @Test fun ask() = shot("40-ask") { AskScreen(Samples.asked, object : AskActions {}) }
    @Test fun askStart() = shot("41-ask-start") { AskScreen(AskState(about = "About “Kitchen plans with Marta”"), object : AskActions {}) }
    @Test fun askSetup() = shot("42-ask-setup") { AskScreen(AskState(about = "About “Kitchen plans with Marta”", hasKey = false), object : AskActions {}) }
    @Test fun consent() = sheet("43-consent", "Send this to Claude?") {
        ConsentSheet(listOf("Your question", "The transcript of “Kitchen plans with Marta”, with speaker names (32 min)"), "Follow-up questions in this chat are sent without asking again.", "About 2 cents on your Anthropic account.", "…", "Send", {}, {})
    }

    @Test fun recorderStart() = shot("50-recorder-start") { RecorderScreen(RecorderView(), object : RecorderActions {}) }
    @Test fun recorderSearching() = shot("51-recorder-searching") { RecorderScreen(RecorderView(Step.SEARCHING), object : RecorderActions {}) }
    @Test fun recorderFound() = shot("52-recorder-found") { RecorderScreen(RecorderView(Step.SEARCHING, listOf(Found("a", "PKT01_1234", -50))), object : RecorderActions {}) }
    @Test fun recorderSeveral() = shot("53-recorder-several") { RecorderScreen(RecorderView(Step.SEARCHING, listOf(Found("a", "PKT01_1234", -50), Found("b", "PKT01_9876", -80))), object : RecorderActions {}) }
    @Test fun recorderTaken() = shot("54-recorder-taken") { RecorderScreen(RecorderView(Step.PROBLEM, problem = Words.trouble(Trouble.TAKEN), locked = true), object : RecorderActions {}) }
    @Test fun recorderReset() = sheet("55-recorder-reset", "Set up your Pocket again") { ResetGuide {} }
    @Test fun recorderPaired() = shot("56-recorder-paired") {
        RecorderScreen(RecorderView(Step.PAIRED, name = "PKT01_1234", status = "3 new recordings fetched", battery = 64, free = "48.2 GB", firmware = "1.8.9", lastSync = "Just now", fastPossible = true), object : RecorderActions {})
    }
    @Test fun recorderBusy() = shot("57-recorder-busy") {
        RecorderScreen(RecorderView(Step.PAIRED, name = "PKT01_1234", status = "Fetching recording 2 of 3", busy = true, progress = 0.6f, battery = 12, free = "48.2 GB", lastSync = "Yesterday, 18:20", removed = 2), object : RecorderActions {})
    }

    @Test fun onPocket() = shot("58-free-up-space") { OnPocketScreen(Samples.onPocket, object : OnPocketActions {}, Samples.onPocket.items!!.take(3).map { it.key }.toSet()) }
    @Test fun onPocketBusy() = shot("59-free-up-space-busy") { OnPocketScreen(Samples.onPocket.copy(busy = true, status = "Deleting from your Pocket"), object : OnPocketActions {}) }
    @Test fun onPocketConfirm() = sheet("59-free-up-space-confirm", "Delete 4 recordings from your Pocket?") { ConfirmOnPocket(Samples.onPocket.items!!, {}, {}) }
    @Test fun crashed() = shot("65-settings-crash-log", { rule.onNodeWithText("Copy last crash log").performScrollTo() }) { SettingsScreen(settings.copy(crashed = "22 December 2026, 23:40"), object : SettingsActions {}) }

    private val settings = SettingsView(
        Settings(hasAiKey = true, language = "de"), "PKT01_1234", "Marta's MacBook", used = "42 recordings, 1.2 GB of audio on this phone.",
        version = org.pocketlibre.android.BuildConfig.VERSION_NAME, tags = Samples.tags,
    )
    @Test fun settings() = shot("60-settings") { SettingsScreen(settings, object : SettingsActions {}) }
    @Test fun settingsTags() = shot("64-settings-tags", { rule.onNodeWithContentDescription("New tag").performScrollTo() }) { SettingsScreen(settings, object : SettingsActions {}) }
    @Test fun speechModel() = sheet("61-speech-model", "Speech model") { ModelSheet(SettingsView(), {}, {}) }
    @Test fun claude() = shot("62-claude") { ClaudeScreen(SettingsView(), object : SettingsActions {}) }
    @Test fun claudeKey() = shot("63-claude-key") { ClaudeScreen(SettingsView(Settings(hasAiKey = true), keyResult = true to "Your key works."), object : SettingsActions {}) }
    @Test fun mac() = shot("70-mac") { MacScreen(MacView(), object : MacActions {}) { _, _ -> } }
    @Test fun macOffline() = shot("73-mac-offline") { MacScreen(MacView(MacStep.PAIRED, MacState.CONNECTED, "Marta's MacBook", "Connected. Everything is up to date", llm = HubLlm(true, "idle", "Qwen3.5 35B-A3B")), object : MacActions {}) { _, _ -> } }
    @Test fun macOfflineMissing() = shot("74-mac-offline-missing") { MacScreen(MacView(MacStep.PAIRED, MacState.CONNECTED, "Marta's MacBook", "Connected. Everything is up to date", llm = HubLlm(false)), object : MacActions {}) { _, _ -> } }
    @Test fun macAuto() = shot("75-mac-auto") { MacScreen(MacView(MacStep.PAIRED, MacState.CONNECTED, "Marta's MacBook", "Connected. Everything is up to date", llm = HubLlm(true, "busy", "Qwen3.5 35B-A3B"), auto = true, queued = 3), object : MacActions {}) { _, _ -> } }
    @Test fun macAutoAway() = shot("76-mac-auto-away") { MacScreen(MacView(MacStep.PAIRED, MacState.AWAY, "Marta's MacBook", "Your Mac isn't reachable right now. Last synced 2 hours ago", auto = true, queued = 1), object : MacActions {}) { _, _ -> } }
    @Test fun macType() = shot("71-mac-type") { MacScreen(MacView(MacStep.TYPE), object : MacActions {}) { _, _ -> } }
    @Test fun macPaired() = shot("72-mac-paired") {
        MacScreen(MacView(MacStep.PAIRED, MacState.CONNECTED, "Marta's MacBook", "Connected. Everything is up to date", conflicts = 1), object : MacActions {}) { _, _ -> }
    }
}
