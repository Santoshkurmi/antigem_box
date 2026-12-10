package ai.antigem.box.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BoxBackground = Color(0xFF0B0F17)
val BoxSurface = Color(0xFF121826)
val BoxSurfaceVariant = Color(0xFF1A2234)
val BoxOutline = Color(0xFF283349)
val BoxAccent = Color(0xFF5EEAD4)
val BoxAccentSecondary = Color(0xFF818CF8)
val BoxSuccess = Color(0xFF34D399)
val BoxWarning = Color(0xFFFBBF24)
val BoxError = Color(0xFFF87171)

private val BoxDarkColors = darkColorScheme(
    primary = BoxAccent,
    onPrimary = Color(0xFF042F2E),
    primaryContainer = Color(0xFF115E59),
    onPrimaryContainer = Color(0xFFCCFBF1),
    secondary = BoxAccentSecondary,
    onSecondary = Color(0xFF1E1B4B),
    secondaryContainer = Color(0xFF312E81),
    onSecondaryContainer = Color(0xFFE0E7FF),
    background = BoxBackground,
    onBackground = Color(0xFFE5ECF6),
    surface = BoxSurface,
    onSurface = Color(0xFFE5ECF6),
    surfaceVariant = BoxSurfaceVariant,
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = BoxOutline,
    error = BoxError,
    onError = Color(0xFF450A0A),
)

@Composable
fun AntiGemBoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BoxDarkColors,
        content = content,
    )
}
