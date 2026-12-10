package app.clouddrop.android.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val BrandBlue = Color(0xFF2563EB)
private val BrandBlueLight = Color(0xFF4F8DFF)
private val BrandCyan = Color(0xFF38BDF8)

private val LightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5EDFF),
    onPrimaryContainer = Color(0xFF102A63),
    secondary = Color(0xFF0EA5B7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDDF6FA),
    onSecondaryContainer = Color(0xFF06343B),
    background = Color(0xFFF6F7F9),
    onBackground = Color(0xFF101418),
    surface = Color.White,
    onSurface = Color(0xFF101418),
    surfaceVariant = Color(0xFFEFF2F6),
    onSurfaceVariant = Color(0xFF5B6672),
    outline = Color(0xFFD5DBE3),
    error = Color(0xFFD92D20),
)

private val DarkColors = darkColorScheme(
    primary = BrandBlueLight,
    onPrimary = Color(0xFF04122E),
    primaryContainer = Color(0xFF1B2B4B),
    onPrimaryContainer = Color(0xFFD7E3FF),
    secondary = BrandCyan,
    onSecondary = Color(0xFF04212B),
    secondaryContainer = Color(0xFF123542),
    onSecondaryContainer = Color(0xFFC9F0FA),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFE6EDF3),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFE6EDF3),
    surfaceVariant = Color(0xFF1F262E),
    onSurfaceVariant = Color(0xFF98A3AD),
    outline = Color(0xFF2A323B),
    error = Color(0xFFFF6B5E),
)

@Composable
fun CloudDropTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
        }
    }
    MaterialTheme(colorScheme = colors, content = content)
}
