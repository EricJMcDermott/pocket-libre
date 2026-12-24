package org.pocketlibre.todotest.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.core.Score
import org.pocketlibre.todotest.core.Scores
import kotlin.math.roundToInt

@Composable
fun ResultsScreen(scores: List<Score>, onShare: (Boolean) -> Unit) = Column {
    var sharing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        TopBar()
        ScreenTitle("Results")
        if (scores.isEmpty()) Text(
            "Nothing yet. Run a model on one of your own transcripts and mark its suggestions. Practice doesn't count.",
            Modifier.padding(horizontal = Pocket.margin, vertical = 20.dp), style = Type.body, color = Pocket.colors.ink,
        ) else Text(
            "A check means good enough: ${(Scores.WANTED_RIGHT * 100).roundToInt()} % right, ${(Scores.WANTED_FOUND * 100).roundToInt()} % found, ${Scores.WANTED_SECONDS} s for five minutes of speech.",
            Modifier.padding(horizontal = Pocket.margin, vertical = 12.dp), style = Type.body, color = Pocket.colors.ink,
        )
        scores.groupBy { it.model }.forEach { (model, rows) ->
            Text(Models.of(model).name, Modifier.padding(horizontal = Pocket.margin).padding(top = 24.dp).semantics { heading() }, style = Type.heading, color = Pocket.colors.ink)
            rows.forEach { ScoreBlock(it) }
        }
        Spacer(Modifier.height(24.dp))
    }
    if (scores.isNotEmpty()) Dock(aboveTabs = true) { PrimaryButton("Share the results", { sharing = true }, Modifier.fillMaxWidth()) }
    if (sharing) Sheet({ sharing = false }, "Share the results") { ShareChoice { sharing = false; onShare(it) } }
}

@Composable
private fun ScoreBlock(score: Score) {
    val c = Pocket.colors
    Column(Modifier.padding(horizontal = Pocket.margin).padding(top = 14.dp)) {
        Text(score.language.label, style = Type.title, color = c.ink)
        FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Figure(percent(score.shareRight), "right", "${score.right} of ${score.suggested}".takeIf { score.suggested > 0 }, score.shareRight?.let { it >= Scores.WANTED_RIGHT })
            Figure(percent(score.shareFound), "found", "${score.found} of ${score.truths}".takeIf { score.truths > 0 }, score.shareFound?.let { it >= Scores.WANTED_FOUND })
            score.paces.forEach { Figure(Words.seconds(it.fiveMinutesMs), "for five min, ${it.chip}", null, it.fiveMinutesMs <= Scores.WANTED_SECONDS * 1000) }
        }
        val more = listOfNotNull(
            "Empty transcripts left empty: ${score.emptyKept} of ${score.empty}".takeIf { score.empty > 0 },
            if (score.saidDone == 0) null else "Says done: ${score.saidDone}, ${score.saidDoneMarked} marked, ${score.stillToDo} still to do",
            "Found including those: ${score.foundWithDone} of ${score.truths}".takeIf { score.foundWithDone > score.found },
            "Same answer when repeated: ${score.repeatsSame} of ${score.repeats}".takeIf { score.repeats > 0 },
            score.paces.joinToString("; ") { "${it.chip}: loads in ${Words.seconds(it.loadMs)}, uses up to ${Words.memory(it.peakMb)}" }.takeIf { it.isNotEmpty() },
            if (score.failures.isEmpty()) "No failures" else score.failures.groupingBy(Words::failure).eachCount().entries.joinToString("; ") { (what, times) -> if (times == 1) what else "$what, $times times" },
            Words.count(score.faults, "answer had", "answers had").plus(" a formal fault").takeIf { score.faults > 0 },
            Words.count(score.unmarked, "transcript").plus(" not fully marked, not counted yet").takeIf { score.unmarked > 0 },
        )
        more.forEach { Quiet(it, Modifier.padding(top = 4.dp)) }
    }
}

private fun percent(share: Double?) = share?.let { "${(it * 100).roundToInt()} %" } ?: "–"

@Composable
private fun Figure(value: String, name: String, of: String?, good: Boolean?) = Column(Modifier.widthIn(min = 76.dp)) {
    val c = Pocket.colors
    Text(if (good == true) "$value ✓" else value, style = Type.heading, color = if (good == true) c.action else c.ink)
    Quiet(name)
    if (of != null) Quiet(of)
}

@Composable
fun ShareChoice(onShare: (Boolean) -> Unit) {
    var withText by rememberSaveable { mutableStateOf(false) }
    Text(
        if (withText) "The file contains your transcripts, their titles, all to-dos and the models' answers. Share it only with someone who may read them."
        else "The file contains numbers, times and marks. No transcripts, titles or to-dos.",
        Modifier.padding(horizontal = Pocket.margin), style = Type.body, color = Pocket.colors.ink,
    )
    ToggleRow("Include the texts", withText, { withText = it })
    PrimaryButton("Share", { onShare(withText) }, Modifier.fillMaxWidth().padding(horizontal = Pocket.margin).padding(top = 8.dp))
}
