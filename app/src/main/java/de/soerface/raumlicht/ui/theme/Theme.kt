package de.soerface.raumlicht.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The app's accent. */
val Amber = Color(0xFFFFB547)

private val DarkAmber = darkColorScheme(
    primary = Amber,
    onPrimary = Color(0xFF2A1A00),
    primaryContainer = Color(0xFF4A3410),
    onPrimaryContainer = Color(0xFFFFDDB0),
    secondary = Color(0xFFD9C3A3),
    onSecondary = Color(0xFF2A1F10),
    secondaryContainer = Color(0xFF3A3024),
    onSecondaryContainer = Color(0xFFF2DFC4),
    background = Color(0xFF0E0E11),
    onBackground = Color(0xFFE8E4DE),
    surface = Color(0xFF0E0E11),
    onSurface = Color(0xFFE8E4DE),
    surfaceVariant = Color(0xFF26252A),
    onSurfaceVariant = Color(0xFFB4AFA8),
    surfaceContainer = Color(0xFF18181C),
    surfaceContainerHigh = Color(0xFF202024),
    surfaceContainerHighest = Color(0xFF2A2A2F),
    surfaceContainerLow = Color(0xFF141417),
    outline = Color(0xFF55524D),
    outlineVariant = Color(0xFF3A3935),
)

/** Dark theme with an amber accent (the agreed design for the whole app). */
@Composable
fun RaumlichtTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkAmber, content = content)
}
