package org.pocketlibre.todotest.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.pocketlibre.todotest.core.Language

val Language.label get() = when (this) {
    Language.GERMAN -> "German"
    Language.ITALIAN -> "Italian"
    Language.ENGLISH -> "English"
}

@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(Pocket.colors.hairline))

@Composable
fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Pocket.colors.ink) =
    IconButton(onClick, Modifier.size(48.dp)) { Icon(icon, label, tint = tint) }

private val ButtonShape = RoundedCornerShape(16.dp)

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Pocket.colors
    Button(
        onClick, modifier.heightIn(min = 54.dp), enabled = enabled, shape = ButtonShape,
        colors = ButtonDefaults.buttonColors(c.action, c.onAction, c.hairline, c.quiet), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
    ) { Text(text, style = Type.title) }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    OutlinedButton(
        onClick, modifier.heightIn(min = 54.dp), shape = ButtonShape, border = BorderStroke(1.dp, c.keyEdge),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ink), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    ) { Text(text, style = Type.title) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Pocket.colors.action) =
    TextButton(onClick, modifier.heightIn(min = 48.dp), shape = RectangleShape, colors = ButtonDefaults.textButtonColors(contentColor = color), contentPadding = PaddingValues(0.dp)) {
        Text(text, style = Type.label)
    }

@Composable
fun TopBar(onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.statusBarsPadding().fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) ToolButton(Icons.Back, "Back", onBack)
        Spacer(Modifier.weight(1f))
        actions()
    }

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(horizontal = Pocket.margin).semantics { heading() }, style = Type.screen, color = Pocket.colors.ink)

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(horizontal = Pocket.margin).padding(top = 28.dp, bottom = 8.dp).semantics { heading() }, style = Type.section, color = Pocket.colors.quiet)

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = Type.meta, color = Pocket.colors.quiet)

/** Something to know, with at most one thing to do about it. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val c = Pocket.colors
    Row(
        modifier.padding(horizontal = Pocket.margin).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.deck).padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Box(Modifier.padding(top = 7.dp).size(8.dp).background(c.amber, CircleShape))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(text, style = Type.label.copy(fontWeight = FontWeight.Normal, lineHeight = 21.sp), color = c.ink)
            if (action != null) QuietButton(action, onAction)
        }
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, detail: String? = null) {
    val c = Pocket.colors
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(horizontal = Pocket.margin, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = Type.title.copy(fontWeight = FontWeight.Normal), color = c.ink)
            if (detail != null) Quiet(detail, Modifier.padding(top = 2.dp))
        }
        Switch(checked, null, colors = SwitchDefaults.colors(c.onAction, c.action, c.action, uncheckedThumbColor = c.quiet, uncheckedTrackColor = c.deck, uncheckedBorderColor = c.keyEdge))
    }
}

/** A row that leads somewhere. */
@Composable
fun LinkRow(title: String, detail: String?, onClick: () -> Unit, trailing: String? = null) {
    val c = Pocket.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = Pocket.margin, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title, color = c.ink)
            if (detail != null) Quiet(detail, Modifier.padding(top = 2.dp))
        }
        if (trailing != null) Text(trailing, Modifier.padding(start = 12.dp), style = Type.label, color = c.amber)
        Icon(Icons.Chevron, null, Modifier.padding(start = 6.dp).size(18.dp), tint = c.quiet)
    }
}

/** A few choices next to each other; they wrap when the type is large. */
@Composable
fun <T> Choices(options: List<Pair<T, String>>, chosen: T?, onChoose: (T) -> Unit, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    FlowRow(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            val on = value == chosen
            Box(
                Modifier.clip(CircleShape).background(if (on) c.action else Color.Transparent).border(1.dp, if (on) c.action else c.keyEdge, CircleShape)
                    .selectable(on, role = Role.RadioButton) { onChoose(value) }.heightIn(min = 48.dp).padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) { Text(label, style = Type.label, color = if (on) c.onAction else c.ink) }
        }
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, singleLine: Boolean = false, style: TextStyle = Type.body, minLines: Int = 1) {
    val c = Pocket.colors
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().semantics { contentDescription = label },
        textStyle = style.copy(color = c.ink), singleLine = singleLine, minLines = minLines, cursorBrush = SolidColor(c.action),
        decorationBox = { inner ->
            Column {
                Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 12.dp)) {
                    if (value.isEmpty()) Text(label, style = style, color = c.quiet)
                    inner()
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.keyEdge))
            }
        },
    )
}

@Composable
fun Sheet(onDismiss: () -> Unit, title: String, content: @Composable ColumnScope.() -> Unit) {
    val c = Pocket.colors
    ModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.paper, contentColor = c.ink,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { Box(Modifier.padding(vertical = 12.dp).size(36.dp, 4.dp).background(c.keyEdge, CircleShape)) },
    ) { SheetBody(title, content) }
}

/** The inside of a [Sheet], apart so that it can be drawn on its own in tests. */
@Composable
fun SheetBody(title: String, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(bottom = 20.dp)) {
        Text(title, Modifier.padding(horizontal = Pocket.margin).padding(top = 4.dp, bottom = 8.dp).semantics { heading() }, style = Type.heading, color = Pocket.colors.ink)
        content()
    }

@Composable
fun ProgressLine(progress: Float?, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    val shown by animateFloatAsState(progress ?: 0f, tween(if (Pocket.still) 0 else 200), label = "progress")
    Box(modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(c.hairline)) {
        if (progress != null) Box(Modifier.fillMaxWidth(shown.coerceIn(0.012f, 1f)).height(3.dp).background(c.action, CircleShape))
    }
}

/** What a page is for, pinned to its lower edge. */
@Composable
fun Dock(aboveTabs: Boolean = false, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().background(Pocket.colors.paper)) {
        Hairline()
        Column(Modifier.fillMaxWidth().then(if (aboveTabs) Modifier else Modifier.navigationBarsPadding()).padding(horizontal = Pocket.margin, vertical = 12.dp), content = content)
    }
