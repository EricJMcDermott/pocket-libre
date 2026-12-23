package org.pocketlibre.android.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type

/** A quick tag, and whether the recording at hand has it. */
@Immutable data class Tag(val id: String, val name: String, val on: Boolean = false)

/** One of several words in a row; the chosen one is underlined. */
@Composable
fun Tab(text: String, on: Boolean, onClick: () -> Unit) {
    val c = Pocket.colors
    val ink by animateColorAsState(if (on) c.ink else c.quiet, tween(if (Pocket.still) 0 else 160), label = "tab")
    Column(
        Modifier.clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).clickable(role = Role.Tab, onClick = onClick)
            .semantics { selected = on }.width(IntrinsicSize.Max).heightIn(min = 48.dp).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, Modifier.padding(bottom = 11.dp), style = Type.label, color = ink, maxLines = 1)
        Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) c.action else Color.Transparent, CircleShape))
    }
}

/** Every tag with a tick, and a line to write a new one on. */
@Composable
fun TagSheet(tags: List<Tag>, onToggle: (Tag) -> Unit, onNew: (String) -> Unit) {
    val c = Pocket.colors
    Column(Modifier.padding(bottom = 16.dp)) {
        tags.forEach { t ->
            Row(
                Modifier.fillMaxWidth().toggleable(t.on, role = Role.Checkbox) { onToggle(t) }.heightIn(min = 56.dp).padding(horizontal = Pocket.margin, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(t.name, Modifier.weight(1f), style = Type.title.copy(fontWeight = FontWeight.Normal), color = c.ink)
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { if (t.on) Icon(Icons.Check, null, tint = c.action) }
            }
        }
        NewTag(onNew, Modifier.padding(horizontal = Pocket.margin).padding(top = 4.dp))
    }
}

@Composable
fun NewTag(onAdd: (String) -> Unit, modifier: Modifier = Modifier) {
    var text by rememberSaveable { mutableStateOf("") }
    fun add() {
        if (text.isNotBlank()) onAdd(text)
        text = ""
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LineField(
            text, { text = it }, Modifier.weight(1f), "+ New tag", "New tag",
            options = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { add() }),
        )
        if (text.isNotBlank()) ToolButton(Icons.Plus, "Add tag", ::add, tint = Pocket.colors.action)
    }
}
