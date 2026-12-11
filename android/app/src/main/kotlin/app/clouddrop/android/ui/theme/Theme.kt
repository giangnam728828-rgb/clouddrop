package app.clouddrop.android.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val CloudDropLightColors = lightColorScheme(
    primary = Color(0xFF246D70),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD1ECE8),
    onPrimaryContainer = Color(0xFF123B3D),
    secondary = Color(0xFF526B78),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE8EC),
    onSecondaryContainer = Color(0xFF1B343D),
    tertiary = Color(0xFF7164A4),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE9E1FA),
    onTertiaryContainer = Color(0xFF352C58),
    background = Color(0xFFF1F4F2),
    onBackground = Color(0xFF172629),
    surface = Color(0xFFFCFDFC),
    onSurface = Color(0xFF172629),
    surfaceVariant = Color(0xFFE7EEEB),
    onSurfaceVariant = Color(0xFF526563),
    outline = Color(0xFF82938F),
    outlineVariant = Color(0xFFD4DEDA),
    error = Color(0xFFB32635),
    onError = Color.White,
    errorContainer = Color(0xFFF8DADD),
    onErrorContainer = Color(0xFF4B1019),
)

private val CloudDropDarkColors = darkColorScheme(
    primary = Color(0xFF82C9C2),
    onPrimary = Color(0xFF07393A),
    primaryContainer = Color(0xFF1D5555),
    onPrimaryContainer = Color(0xFFB8F0E9),
    secondary = Color(0xFFB0C6CB),
    onSecondary = Color(0xFF1B3438),
    secondaryContainer = Color(0xFF344B50),
    onSecondaryContainer = Color(0xFFD3E8E9),
    tertiary = Color(0xFFC4B6F1),
    onTertiary = Color(0xFF35295D),
    tertiaryContainer = Color(0xFF514477),
    onTertiaryContainer = Color(0xFFE8DFFF),
    background = Color(0xFF11191B),
    onBackground = Color(0xFFE8F0ED),
    surface = Color(0xFF1A2426),
    onSurface = Color(0xFFE8F0ED),
    surfaceVariant = Color(0xFF273437),
    onSurfaceVariant = Color(0xFFB1C2BE),
    outline = Color(0xFF829590),
    outlineVariant = Color(0xFF3E504D),
    error = Color(0xFFFFB4B9),
    onError = Color(0xFF680018),
    errorContainer = Color(0xFF8C2533),
    onErrorContainer = Color(0xFFFFDADC),
)

private val CloudDropTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 54.sp, lineHeight = 60.sp, letterSpacing = (-1.5).sp, fontWeight = FontWeight.Bold),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 42.sp, lineHeight = 48.sp, letterSpacing = (-1.0).sp, fontWeight = FontWeight.Bold),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 32.sp, lineHeight = 39.sp, letterSpacing = (-0.7).sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 27.sp, lineHeight = 34.sp, letterSpacing = (-0.5).sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 23.sp, lineHeight = 30.sp, letterSpacing = (-0.35).sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 20.sp, lineHeight = 27.sp, letterSpacing = (-0.2).sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 23.sp, letterSpacing = (-0.05).sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.1.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = 0.12.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp, letterSpacing = 0.14.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.16.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.18.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.18.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun CloudDropTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insets = WindowCompat.getInsetsController(window, view)
            insets.isAppearanceLightStatusBars = !darkTheme
            insets.isAppearanceLightNavigationBars = !darkTheme
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
    }

    MaterialTheme(
        colorScheme = if (darkTheme) CloudDropDarkColors else CloudDropLightColors,
        typography = CloudDropTypography,
        content = content,
    )
}
