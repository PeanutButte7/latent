package dev.rangefinder.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Material 3 Expressive in the app's one colour scheme, which is dark whatever the system says. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RangefinderTheme(content: @Composable () -> Unit) {
    MaterialExpressiveTheme(
        colorScheme = RangefinderColors,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/**
 * For what says that the camera is connected, and nothing else: the status, the battery, progress over
 * the connection, the lamp on the model. Made for text on any surface of the scheme.
 */
@Suppress("UnusedReceiverParameter") // It is a colour of the scheme like any other, to those who use it.
val ColorScheme.connected: Color get() = ConnectedGreen

private val ConnectedGreen = Color(0xFF4ADE80)

/** Near-black and neutral, for the photos and the camera to stand out, with one accent: warm, like light on its metal. */
internal val RangefinderColors = darkColorScheme(
    primary = Color(0xFFF2C08C),
    onPrimary = Color(0xFF452B08),
    primaryContainer = Color(0xFF5F401C),
    onPrimaryContainer = Color(0xFFFFDDBA),
    inversePrimary = Color(0xFF7B5730),
    secondary = Color(0xFFD5C4B2),
    onSecondary = Color(0xFF392F23),
    secondaryContainer = Color(0xFF393530),
    onSecondaryContainer = Color(0xFFF0E3D6),
    tertiary = Color(0xFFC3CBD6),
    onTertiary = Color(0xFF2C333C),
    tertiaryContainer = Color(0xFF3B434D),
    onTertiaryContainer = Color(0xFFDFE7F2),
    // The same as window_background in themes.xml.
    background = Color(0xFF0F1012),
    onBackground = Color(0xFFE6E6E9),
    surface = Color(0xFF0F1012),
    onSurface = Color(0xFFE6E6E9),
    surfaceVariant = Color(0xFF3A3C41),
    onSurfaceVariant = Color(0xFFB4B6BC),
    surfaceTint = Color(0xFFF2C08C),
    inverseSurface = Color(0xFFE6E6E9),
    inverseOnSurface = Color(0xFF2B2D31),
    outline = Color(0xFF8A8C93),
    outlineVariant = Color(0xFF3A3C41),
    surfaceDim = Color(0xFF0F1012),
    surfaceBright = Color(0xFF36383D),
    surfaceContainerLowest = Color(0xFF0A0B0C),
    surfaceContainerLow = Color(0xFF16181A),
    surfaceContainer = Color(0xFF1B1D20),
    surfaceContainerHigh = Color(0xFF25272B),
    surfaceContainerHighest = Color(0xFF303237),
    scrim = Color.Black,
)
