package app.clouddrop.android.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val CloudDropColors = darkColorScheme(
    primary = Color(0xFF4CA3FF),
    onPrimary = Color(0xFF06162C),
    primaryContainer = Color(0xFF153B70),
    onPrimaryContainer = Color(0xFFDCEBFF),
    secondary = Color(0xFF77C7FF),
    onSecondary = Color(0xFF09213C),
    secondaryContainer = Color(0xFF183754),
    onSecondaryContainer = Color(0xFFD6E9FF),
    tertiary = Color(0xFF9AABFF),
    onTertiary = Color(0xFF111B45),
    tertiaryContainer = Color(0xFF293563),
    onTertiaryContainer = Color(0xFFE2E7FF),
    background = Color(0xFF080C15),
    onBackground = Color(0xFFF1F5FF),
    surface = Color(0xFF151E2E),
    onSurface = Color(0xFFF1F5FF),
    surfaceVariant = Color(0xFF202B3D),
    onSurfaceVariant = Color(0xFFBAC7DB),
    outline = Color(0xFF71829B),
    outlineVariant = Color(0xFF43536B),
    error = Color(0xFFFF777F),
    onError = Color(0xFF31070D),
    errorContainer = Color(0xFF5C202B),
    onErrorContainer = Color(0xFFFFDADD),
)

private val CloudDropTypography = Typography(
    headlineLarge = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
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
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = false
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
    }
    MaterialTheme(
        colorScheme = CloudDropColors,
        typography = CloudDropTypography,
        content = content,
    )
}
