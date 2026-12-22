package org.pocketlibre.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Ivory = Color(0xFFFAF9F5)
val NearBlack = Color(0xFF202421)
val Forest = Color(0xFF185D4A)
val Amber = Color(0xFFB36B1B)
val DarkBg = Color(0xFF121614)
val PaleMint = Color(0xFFC8E6D8)
val HairlineLight = Color(0x33202421)
val HairlineDark = Color(0x33C8E6D8)

private val LightColors = lightColorScheme(
    primary = Forest,
    onPrimary = Ivory,
    secondary = Forest,
    onSecondary = Ivory,
    tertiary = Amber,
    background = Ivory,
    onBackground = NearBlack,
    surface = Ivory,
    onSurface = NearBlack,
    surfaceVariant = Color(0xFFF0EEE6),
    onSurfaceVariant = Color(0xFF4A524C),
    outline = HairlineLight,
    error = Color(0xFF8B2E2E),
)

private val DarkColors = darkColorScheme(
    primary = PaleMint,
    onPrimary = DarkBg,
    secondary = PaleMint,
    onSecondary = DarkBg,
    tertiary = Amber,
    background = DarkBg,
    onBackground = Color(0xFFE8EDE9),
    surface = DarkBg,
    onSurface = Color(0xFFE8EDE9),
    surfaceVariant = Color(0xFF1C221F),
    onSurfaceVariant = Color(0xFFA8B5AD),
    outline = HairlineDark,
    error = Color(0xFFE8A0A0),
)

val PocketTypography = androidx.compose.material3.Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 17.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
    ),
)

@Composable
fun PocketLibreTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = PocketTypography,
        content = content,
    )
}
