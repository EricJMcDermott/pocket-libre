package org.pocketlibre.android.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.pocketlibre.android.playback.PlaybackState
import org.pocketlibre.android.ui.theme.Pocket
import org.pocketlibre.android.ui.theme.Type
import org.pocketlibre.core.text.Clock

private fun speedLabel(s: Float) = (if (s % 1f == 0f) s.toInt().toString() else s.toString().trimEnd('0')) + "×"

/** The player at the foot of a recording: a strip of sound and a few keys, like the face of a small machine. */
@Composable
fun Deck(
    peaks: ByteArray?,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    marks: List<Long>,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onMark: () -> Unit,
    modifier: Modifier = Modifier,
    problem: String? = null,
) {
    val c = Pocket.colors
    var finger by remember { mutableStateOf<Long?>(null) }
    val shown = finger ?: positionMs
    Column(
        modifier.fillMaxWidth()
            .background(c.deck, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
            .drawBehind { drawLine(c.hairline, Offset(26.dp.toPx(), 0f), Offset(size.width - 26.dp.toPx(), 0f), 1.dp.toPx()) }
            .navigationBarsPadding().padding(horizontal = Pocket.margin).padding(top = 14.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (problem != null) Text(problem, Modifier.fillMaxWidth().padding(bottom = 6.dp), style = Type.meta, color = c.amber)
        Waveform(peaks, shown, durationMs, marks, onSeek, { finger = it }, height = 60.dp)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(Clock.short(shown), style = Type.clock, color = if (finger != null) c.action else c.ink)
            Text("−" + Clock.short(durationMs - shown), Modifier.semantics { contentDescription = "${Clock.short(durationMs - shown)} left" }, style = Type.clock, color = c.quiet)
        }
        Row(Modifier.fillMaxWidth().widthIn(max = 420.dp).padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Speed(speed, onSpeed)
            Key("Back ten seconds", { onSkip(-10_000) }) { SkipFace("−10") }
            Key(if (playing) "Pause" else "Play", onToggle, size = 72.dp, strong = true) {
                Icon(if (playing) Icons.Pause else Icons.Play, null, Modifier.size(32.dp), tint = c.onAction)
            }
            Key("Forward ten seconds", { onSkip(10_000) }) { SkipFace("+10") }
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) { ToolButton(Icons.Bookmark, "Mark this moment", onMark) }
        }
    }
}

@Composable
private fun SkipFace(text: String) = Text(text, style = Type.clock.copy(fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { 15.dp.toSp() }), color = Pocket.colors.ink, maxLines = 1)

@Composable
private fun Speed(speed: Float, onSpeed: (Float) -> Unit) {
    val c = Pocket.colors
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(52.dp).clickable(role = Role.Button, onClickLabel = "Change speed") { open = true }.semantics { contentDescription = "Speed, ${speedLabel(speed)}" },
            contentAlignment = Alignment.Center,
        ) { Text(speedLabel(speed), style = Type.clock.copy(fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { 15.dp.toSp() }), color = c.ink) }
        DropdownMenu(open, { open = false }, containerColor = c.key) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { s ->
                DropdownMenuItem({ Text(speedLabel(s), style = Type.body, color = if (s == speed) c.action else c.ink) }, { open = false; onSpeed(s) })
            }
        }
    }
}

/** Keeps playback in reach on every other screen. */
@Composable
fun MiniPlayer(state: PlaybackState, onOpen: () -> Unit, onToggle: () -> Unit, onClose: () -> Unit) {
    val c = Pocket.colors
    Column(Modifier.fillMaxWidth().background(c.deck)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(c.hairline)) {
            if (state.durationMs > 0) Box(Modifier.fillMaxWidth((state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)).height(2.dp).background(c.action))
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClickLabel = "Open recording", onClick = onOpen).padding(start = Pocket.margin, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(state.title, style = Type.label, color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${Clock.short(state.positionMs)} of ${Clock.short(state.durationMs)}", style = Type.meta, color = c.quiet)
            }
            ToolButton(if (state.playing) Icons.Pause else Icons.Play, if (state.playing) "Pause" else "Play", onToggle)
            ToolButton(Icons.Close, "Close player", onClose, tint = c.quiet)
        }
    }
}

@Composable
fun BottomBar(tasks: Boolean, onLibrary: () -> Unit, onTasks: () -> Unit) {
    val c = Pocket.colors
    Column(Modifier.fillMaxWidth().background(c.paper)) {
        Hairline()
        Row(Modifier.fillMaxWidth().navigationBarsPadding()) {
            Destination("Library", Icons.Library, !tasks, onLibrary, Modifier.weight(1f))
            Destination("Tasks", Icons.Tasks, tasks, onTasks, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Destination(text: String, icon: ImageVector, on: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val c = Pocket.colors
    Column(
        modifier.clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.heightIn(min = 60.dp).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (on) c.action else c.quiet)
        Spacer(Modifier.height(2.dp))
        Text(text, style = Type.meta.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = if (on) c.action else c.quiet)
    }
}

private var androidx.compose.ui.semantics.SemanticsPropertyReceiver.selected: Boolean
    get() = error("write only")
    set(value) { this[androidx.compose.ui.semantics.SemanticsProperties.Selected] = value }
