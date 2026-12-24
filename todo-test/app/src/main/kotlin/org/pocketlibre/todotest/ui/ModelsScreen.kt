package org.pocketlibre.todotest.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.pocketlibre.todotest.core.ModelSpec
import org.pocketlibre.todotest.core.Models
import org.pocketlibre.todotest.models.Held

/** [metered] is asked at the moment of the tap: true means mobile data or a paid network. */
@Composable
fun ModelsScreen(held: Map<String, Held>, free: Long, metered: () -> Boolean, onDownload: (ModelSpec) -> Unit, onPause: (ModelSpec) -> Unit, onDelete: (ModelSpec) -> Unit) {
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        TopBar()
        ScreenTitle("Models")
        Text(
            "Each one is downloaded once from Hugging Face. After that everything runs on this phone, without internet. ${Words.size(free)} are free.",
            Modifier.padding(horizontal = Pocket.margin).padding(top = 12.dp, bottom = 12.dp), style = Type.body, color = Pocket.colors.ink,
        )
        Models.all.forEach { model ->
            Hairline(Modifier.padding(horizontal = Pocket.margin))
            ModelBlock(model, held.getValue(model.id), { if (metered()) asking = model.id else onDownload(model) }, { onPause(model) }, { removing = model.id })
        }
    }
    asking?.let { id ->
        val model = Models.of(id)
        Sheet({ asking = null }, "Use mobile data?") { Confirm("You are not on Wi-Fi. ${model.name} is ${Words.size(model.bytes)}.", "Download anyway") { asking = null; onDownload(model) } }
    }
    removing?.let { id ->
        val model = Models.of(id)
        Sheet({ removing = null }, "Remove ${model.name}?") { Confirm("This frees its space. Your marks and results stay.", "Remove") { removing = null; onDelete(model) } }
    }
}

@Composable
private fun ModelBlock(model: ModelSpec, state: Held, onDownload: () -> Unit, onPause: () -> Unit, onRemove: () -> Unit) {
    val c = Pocket.colors
    val links = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(horizontal = Pocket.margin, vertical = 18.dp)) {
        Text(model.name, Modifier.semantics { heading() }, style = Type.heading, color = c.ink)
        Quiet("${model.maker} · ${Words.size(model.bytes)} · ${model.note}", Modifier.padding(top = 2.dp))
        QuietButton("License: ${model.license}", { links.openUri(model.licenseUrl) })
        val done = when (state) {
            is Held.Loading -> state.done
            is Held.Checking -> state.done
            is Held.Paused -> state.done
            else -> null
        }
        val words = when (state) {
            Held.Absent -> null
            Held.Waiting -> "Waiting for the other download"
            is Held.Loading -> "${Words.size(state.done)} of ${Words.size(model.bytes)}"
            is Held.Checking -> "Checking the file"
            is Held.Paused -> "${state.why ?: "Paused."} ${Words.size(state.done)} of ${Words.size(model.bytes)} are here."
            is Held.Ready -> "On this phone, ${Words.size(state.bytes)}"
        }
        if (words != null) Text(words, Modifier.padding(bottom = 10.dp), style = Type.label, color = if (state is Held.Paused && state.why != null) c.amber else c.ink)
        if (done != null) ProgressLine(done.toFloat() / model.bytes, Modifier.padding(bottom = 14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            when (state) {
                Held.Absent -> PrimaryButton("Download", onDownload)
                is Held.Paused -> {
                    PrimaryButton("Continue", onDownload)
                    QuietButton("Remove", onRemove, color = c.danger)
                }
                is Held.Ready -> QuietButton("Remove", onRemove, color = c.danger)
                else -> SecondaryButton("Pause", onPause)
            }
        }
    }
}
