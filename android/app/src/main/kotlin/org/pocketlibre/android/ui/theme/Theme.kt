package org.pocketlibre.android.ui.theme

import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Paper, ink and one colour for things you can press. Amber means "look here". */
@Immutable
data class Palette(
    val paper: Color,
    /** The slightly lifted surface of the player and sheets. */
    val deck: Color,
    val key: Color,
    val keyEdge: Color,
    val ink: Color,
    val quiet: Color,
    val hairline: Color,
    val action: Color,
    val onAction: Color,
    val tint: Color,
    val amber: Color,
    /** Behind words that were searched for. */
    val found: Color,
    val danger: Color,
    val wave: Color,
    val voices: List<Color>,
    val dark: Boolean,
)

val LightPalette = Palette(
    paper = Color(0xFFFAF9F5), deck = Color(0xFFF3F1EA), key = Color(0xFFFDFCF9), keyEdge = Color(0xFFDCD8CB),
    ink = Color(0xFF202421), quiet = Color(0xFF5F665F), hairline = Color(0xFFE4E1D7),
    action = Color(0xFF185D4A), onAction = Color(0xFFFFFFFF), tint = Color(0xFFE1EBE4),
    amber = Color(0xFF8A5300), found = Color(0xFFF6DFB8), danger = Color(0xFFA23B2A), wave = Color(0xFFBDBBAE),
    voices = listOf(Color(0xFF185D4A), Color(0xFF8A4B2A), Color(0xFF3D5A80), Color(0xFF7A4069), Color(0xFF6B6418), Color(0xFF4A5560)),
    dark = false,
)

val DarkPalette = Palette(
    paper = Color(0xFF121614), deck = Color(0xFF1A1F1C), key = Color(0xFF252B28), keyEdge = Color(0xFF37403B),
    ink = Color(0xFFE8EBE6), quiet = Color(0xFF9FA8A1), hairline = Color(0xFF282F2B),
    action = Color(0xFFA5DCC8), onAction = Color(0xFF0C2B22), tint = Color(0xFF1F332B),
    amber = Color(0xFFE9B768), found = Color(0xFF54411F), danger = Color(0xFFF0A08F), wave = Color(0xFF4B544F),
    voices = listOf(Color(0xFFA5DCC8), Color(0xFFE5B392), Color(0xFFA9C4E6), Color(0xFFDDB0CF), Color(0xFFD6CE86), Color(0xFFB9C3CC)),
    dark = true,
)

private val LocalPalette = staticCompositionLocalOf { LightPalette }
private val LocalStill = staticCompositionLocalOf { false }

object Pocket {
    val colors: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

    /** The person asked Android for no animations. */
    val still: Boolean @Composable @ReadOnlyComposable get() = LocalStill.current

    val margin = 20.dp
}

private const val TABULAR = "tnum"

object Type {
    val screen = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.4).sp)
    val heading = TextStyle(fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp)
    val title = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium)
    /** For the one text on a page that is there to be read first. */
    val brief = TextStyle(fontSize = 18.sp, lineHeight = 27.sp)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
    val label = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val meta = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFeatureSettings = TABULAR)
    val section = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR)
    val clock = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR)
}

@Composable
fun PocketTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) DarkPalette else LightPalette
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = c.action, onPrimary = c.onAction, primaryContainer = c.tint, onPrimaryContainer = c.ink,
        secondary = c.action, onSecondary = c.onAction, secondaryContainer = c.tint, onSecondaryContainer = c.ink,
        tertiary = c.amber, background = c.paper, onBackground = c.ink, surface = c.paper, onSurface = c.ink,
        surfaceVariant = c.deck, onSurfaceVariant = c.quiet, surfaceContainerLowest = c.paper, surfaceContainerLow = c.deck,
        surfaceContainer = c.deck, surfaceContainerHigh = c.deck, surfaceContainerHighest = c.key, outline = c.keyEdge,
        outlineVariant = c.hairline, error = c.danger, surfaceTint = Color.Transparent, inverseSurface = c.ink, inverseOnSurface = c.paper,
        inversePrimary = if (dark) LightPalette.action else DarkPalette.action,
    )
    val context = LocalContext.current
    val still = remember(context) { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    CompositionLocalProvider(LocalPalette provides c, LocalStill provides still) {
        MaterialTheme(
            colorScheme = scheme,
            typography = Typography(bodyLarge = Type.body, bodyMedium = Type.body, bodySmall = Type.meta, titleLarge = Type.heading, titleMedium = Type.title, labelLarge = Type.label),
            shapes = Shapes(extraSmall = RoundedCornerShape(12.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp)),
            content = content,
        )
    }
}
