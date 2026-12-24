package org.pocketlibre.android.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type

@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(Pocket.colors.hairline))

/** A physical key: a soft edge, a little depth, and it gives under the finger. */
@Composable
fun Key(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    strong: Boolean = false,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val c = Pocket.colors
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val depth by animateFloatAsState(if (pressed) 0f else 1f, tween(if (Pocket.still) 0 else 110), label = "key")
    val face = if (strong) c.action else c.key
    val light = lerp(face, Color.White, if (c.dark) 0.06f else if (strong) 0.09f else 0.5f)
    val shade = lerp(face, Color.Black, if (c.dark) 0.12f else 0.045f)
    Box(
        modifier
            .size(size)
            .scale(0.955f + 0.045f * depth)
            .shadow((if (strong) 5.dp else 2.5.dp) * depth, CircleShape, ambientColor = Color.Black.copy(alpha = 0.5f), spotColor = Color.Black.copy(alpha = 0.55f))
            .clip(CircleShape)
            .background(Brush.verticalGradient(if (pressed) listOf(shade, face) else listOf(light, shade)))
            .border(1.dp, if (strong) shade else c.keyEdge, CircleShape)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button) {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                onClick()
            }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Pocket.colors.ink, enabled: Boolean = true) {
    IconButton(onClick, modifier.size(48.dp), enabled = enabled) { Icon(icon, label, tint = if (enabled) tint else tint.copy(alpha = 0.35f)) }
}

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
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = Pocket.colors
    OutlinedButton(
        onClick, modifier.heightIn(min = 54.dp), enabled = enabled, shape = ButtonShape, border = BorderStroke(1.dp, c.keyEdge),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ink), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
    ) { Text(text, style = Type.title) }
}

/** For what can't be undone. */
@Composable
fun DangerButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    androidx.compose.material3.Button(
        onClick, modifier, shape = RoundedCornerShape(16.dp), colors = androidx.compose.material3.ButtonDefaults.buttonColors(c.danger, c.paper),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 15.dp),
    ) { Text(text, style = Type.title, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Pocket.colors.action, enabled: Boolean = true) =
    TextButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, colors = ButtonDefaults.textButtonColors(contentColor = color), contentPadding = PaddingValues(horizontal = 12.dp)) {
        Text(text, style = Type.label)
    }

/** Back arrow and actions; the title sits below, in the page, where it has room. */
@Composable
fun TopBar(onBack: (() -> Unit)? = null, title: String? = null, backIcon: ImageVector = Icons.Back, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.statusBarsPadding().fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) ToolButton(backIcon, if (backIcon === Icons.Close) "Close" else "Back", onBack)
        if (title != null) {
            Text(title, Modifier.weight(1f).padding(start = if (onBack == null) 12.dp else 4.dp), style = Type.title, color = Pocket.colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Spacer(Modifier.weight(1f))
        }
        actions()
    }
}

@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(horizontal = Pocket.margin).semantics { heading() }, style = Type.screen, color = Pocket.colors.ink)

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(horizontal = Pocket.margin).padding(top = 28.dp, bottom = 8.dp).semantics { heading() }, style = Type.section, color = Pocket.colors.quiet)

/** Something to know, with at most one thing to do about it. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, action: String? = null, attention: Boolean = true, onAction: () -> Unit = {}, onDismiss: (() -> Unit)? = null) {
    val c = Pocket.colors
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.deck).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(if (attention) c.amber else c.action, CircleShape))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = if (action != null) 0.dp else 10.dp)) {
            Text(text, style = Type.body.copy(fontSize = Type.label.fontSize, lineHeight = androidx.compose.ui.unit.TextUnit(21f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink)
            if (action != null) TextButton(onAction, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(0.dp)) { Text(action, style = Type.label, color = c.action) }
        }
        if (onDismiss != null) ToolButton(Icons.Close, "Dismiss", onDismiss, tint = c.quiet)
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true) {
    val c = Pocket.colors
    Row(
        modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(horizontal = Pocket.margin, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = Type.title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = c.ink)
            if (detail != null) Text(detail, Modifier.padding(top = 2.dp), style = Type.meta, color = c.quiet)
        }
        Switch(
            checked, null, enabled = enabled,
            colors = SwitchDefaults.colors(c.onAction, c.action, c.action, uncheckedThumbColor = c.quiet, uncheckedTrackColor = c.deck, uncheckedBorderColor = c.keyEdge),
        )
    }
}

@Composable
fun LinkRow(title: String, onClick: () -> Unit, modifier: Modifier = Modifier, value: String? = null, detail: String? = null, icon: ImageVector? = null, color: Color = Pocket.colors.ink, chevron: Boolean = true) {
    val c = Pocket.colors
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = Pocket.margin, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (color == c.ink) c.quiet else color)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = color)
            if (detail != null) Text(detail, Modifier.padding(top = 2.dp), style = Type.meta, color = c.quiet)
        }
        if (value != null) Text(value, Modifier.padding(start = 12.dp), style = Type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = c.quiet)
        if (chevron) Icon(Icons.Chevron, null, Modifier.padding(start = 4.dp).size(18.dp), tint = c.quiet)
    }
}

@Composable
fun ChoiceRow(title: String, selected: Boolean, onClick: () -> Unit, detail: String? = null, enabled: Boolean = true) {
    val c = Pocket.colors
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = Pocket.margin, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = c.ink.copy(alpha = if (enabled) 1f else 0.45f))
            if (detail != null) Text(detail, Modifier.padding(top = 2.dp), style = Type.meta, color = c.quiet)
        }
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { if (selected) Icon(Icons.Check, null, tint = c.action) }
    }
}

/** A field on the page rather than in a box: a line to write on. */
@Composable
fun LineField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    label: String = placeholder,
    style: TextStyle = Type.body,
    singleLine: Boolean = true,
    line: Boolean = true,
    options: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    transformation: VisualTransformation = VisualTransformation.None,
) {
    val c = Pocket.colors
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().semantics { contentDescription = label },
        textStyle = style.copy(color = c.ink), singleLine = singleLine, cursorBrush = SolidColor(c.action),
        keyboardOptions = options, keyboardActions = actions, visualTransformation = transformation,
        decorationBox = { inner ->
            Column {
                Box(Modifier.heightIn(min = 48.dp).padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = style, color = c.quiet)
                    inner()
                }
                if (line) Box(Modifier.fillMaxWidth().height(1.dp).background(c.keyEdge))
            }
        },
    )
}

@Composable
fun Sheet(onDismiss: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = Pocket.colors
    ModalBottomSheet(
        onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.paper, contentColor = c.ink,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { Box(Modifier.padding(vertical = 12.dp).size(36.dp, 4.dp).background(c.keyEdge, CircleShape)) },
    ) {
        SheetBody(title, content)
    }
}

/** The inside of a [Sheet], apart so that it can be drawn on its own in tests. */
@Composable
fun SheetBody(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(bottom = 20.dp),
    ) {
        if (title != null) Text(title, Modifier.padding(horizontal = Pocket.margin).padding(top = 4.dp, bottom = 8.dp).semantics { heading() }, style = Type.heading, color = Pocket.colors.ink)
        content()
    }
}

/** A thin line that fills up; indeterminate work is described in words instead of with a spinner. */
@Composable
fun ProgressLine(progress: Float?, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    val shown by animateFloatAsState(progress ?: 0f, tween(if (Pocket.still) 0 else 200), label = "progress")
    Box(modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(c.hairline)) {
        if (progress != null) Box(Modifier.fillMaxWidth(shown.coerceIn(0.012f, 1f)).height(3.dp).background(c.action, CircleShape))
    }
}

@Composable
fun Tick(checked: Boolean, label: String, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = Pocket.colors
    val haptics = LocalHapticFeedback.current
    val still = Pocket.still
    val size = remember { Animatable(1f) }
    var before by remember { mutableStateOf(checked) }
    LaunchedEffect(checked) {
        if (checked && !before && !still) {
            size.snapTo(0.8f)
            size.animateTo(1f, spring(0.6f, 900f))
        } else size.snapTo(1f)
        before = checked
    }
    Box(
        modifier.sizeIn(48.dp, 48.dp).toggleable(checked, role = Role.Checkbox) {
            haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
            onChange(it)
        }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.graphicsLayer { scaleX = size.value; scaleY = size.value }.size(24.dp).clip(CircleShape).background(if (checked) c.action else Color.Transparent).border(1.6.dp, if (checked) c.action else c.quiet, CircleShape),
            contentAlignment = Alignment.Center,
        ) { if (checked) Icon(Icons.Check, null, Modifier.size(16.dp), tint = c.onAction) }
    }
}

@Composable
fun ButtonColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().padding(horizontal = Pocket.margin), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
