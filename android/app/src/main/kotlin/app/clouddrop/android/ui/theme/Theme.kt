package app.clouddrop.android.ui.theme

import android.app.Activity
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

private val CloudDropDarkColors = darkColorScheme(
    primary = Color(0xFF6AAEFF),
    onPrimary = Color(0xFF071B30),
    primaryContainer = Color(0xFF254B76),
    onPrimaryContainer = Color(0xFFDCEBFF),
    secondary = Color(0xFF9DB2C8),
    onSecondary = Color(0xFF172331),
    secondaryContainer = Color(0xFF293A4D),
    onSecondaryContainer = Color(0xFFE0EAF4),
    tertiary = Color(0xFF78C7C1),
    onTertiary = Color(0xFF092B2A),
    tertiaryContainer = Color(0xFF204B49),
    onTertiaryContainer = Color(0xFFC5F2ED),
    background = Color(0xFF11161D),
    onBackground = Color(0xFFF0F3F7),
    surface = Color(0xFF1B222B),
    onSurface = Color(0xFFF0F3F7),
    surfaceVariant = Color(0xFF252E39),
    onSurfaceVariant = Color(0xFFB3BFCC),
    outline = Color(0xFF748293),
    outlineVariant = Color(0xFF414D5A),
    error = Color(0xFFFF777E),
    onError = Color(0xFF31070D),
    errorContainer = Color(0xFF5A252C),
    onErrorContainer = Color(0xFFFFDADD),
)

private val CloudDropLightColors = lightColorScheme(
    primary = Color(0xFF176BD1),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E8FF),
    onPrimaryContainer = Color(0xFF102F55),
    secondary = Color(0xFF526579),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE5EF),
    onSecondaryContainer = Color(0xFF1B2B3B),
    tertiary = Color(0xFF287B76),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFC8EEEA),
    onTertiaryContainer = Color(0xFF103B38),
    background = Color(0xFFF1F4F8),
    onBackground = Color(0xFF17212C),
    surface = Color(0xFFFCFDFE),
    onSurface = Color(0xFF17212C),
    surfaceVariant = Color(0xFFE7ECF2),
    onSurfaceVariant = Color(0xFF526171),
    outline = Color(0xFF8794A3),
    outlineVariant = Color(0xFFC4CDD7),
    error = Color(0xFFB32634),
    onError = Color.White,
    errorContainer = Color(0xFFF9DADD),
    onErrorContainer = Color(0xFF4E1018),
)

private val CloudDropTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 30.sp,
        lineHeight = 37.sp,
        letterSpacing = (-0.55).sp,
        fontWeight = FontWeight.Bold,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 26.sp,
        lineHeight = 33.sp,
        letterSpacing = (-0.35).sp,
        fontWeight = FontWeight.Bold,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 22.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.25).sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 19.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.18).sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.1).sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.05.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.05.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.08.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        letterSpacing = 0.12.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.12.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun CloudDropTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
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
