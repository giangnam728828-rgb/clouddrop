package app.clouddrop.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip as MaterialFilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton as MaterialOutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton as MaterialTextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.Shape
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class Tone { Neutral, Good, Warn, Bad }

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var i = 0
    while (value >= 1024 && i < units.size - 1) {
        value /= 1024
        i++
    }
    return if (value >= 100 || i == 0) {
        String.format(Locale.US, "%.0f %s", value, units[i])
    } else {
        String.format(Locale.US, "%.1f %s", value, units[i])
    }
}

fun formatRemaining(remainingMs: Long?, permanent: Boolean): String {
    if (permanent || remainingMs == null) return "永久有效"
    if (remainingMs <= 0) return "已过期"
    val days = TimeUnit.MILLISECONDS.toDays(remainingMs)
    val hours = TimeUnit.MILLISECONDS.toHours(remainingMs) % 24
    val minutes = TimeUnit.MILLISECONDS.toMinutes(remainingMs) % 60
    return when {
        days >= 1 -> "剩 $days 天"
        hours >= 1 -> "剩 $hours 小时"
        else -> "剩 ${minutes.coerceAtLeast(1)} 分钟"
    }
}

fun formatDate(ms: Long): String {
    if (ms <= 0) return "—"
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
    return fmt.format(java.util.Date(ms))
}

/**
 * Neutral graphite page field with two restrained light pools.
 * Cards stay mostly matte so real backdrop glass on floating controls has contrast.
 */
@Composable
fun GlassPageBackground(content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxSize().background(scheme.background)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        scheme.background,
                        scheme.background.copy(alpha = 0.94f),
                        scheme.background,
                    ),
                ),
            )
            val first = androidx.compose.ui.geometry.Offset(size.width * 0.06f, size.height * 0.08f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        scheme.primary.copy(alpha = 0.13f),
                        scheme.primary.copy(alpha = 0.045f),
                        Color.Transparent,
                    ),
                    center = first,
                    radius = size.maxDimension * 0.56f,
                ),
                radius = size.maxDimension * 0.56f,
                center = first,
            )
            val second = androidx.compose.ui.geometry.Offset(size.width * 0.96f, size.height * 0.74f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        scheme.tertiary.copy(alpha = 0.075f),
                        scheme.tertiary.copy(alpha = 0.025f),
                        Color.Transparent,
                    ),
                    center = second,
                    radius = size.maxDimension * 0.50f,
                ),
                radius = size.maxDimension * 0.50f,
                center = second,
            )
        }
        content()
    }
}

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(23.dp)
    val isDark = MaterialTheme.colorScheme.background.red < 0.5f
    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(spring(dampingRatio = 0.84f, stiffness = 460f))
            .shadow(
                elevation = 5.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = if (isDark) 0.18f else 0.06f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.16f else 0.05f),
            )
            .border(
                width = 0.7.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (isDark) 0.15f else 0.78f),
                        Color.White.copy(alpha = if (isDark) 0.065f else 0.46f),
                        Color.White.copy(alpha = if (isDark) 0.025f else 0.24f),
                    ),
                ),
                shape = shape,
            ),
        shape = shape,
        colors = CardDefaults.cardColors(
            // Main cards are matte graphite / porcelain, not fake glass.
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = if (isDark) 0.96f else 0.91f),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            content()
        }
    }
}

@Composable
private fun animatedPressModifier(
    modifier: Modifier,
    interactionSource: MutableInteractionSource,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.975f else 1f,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = 620f),
        label = "press-scale",
    )
    return modifier.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun AnimatedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(15.dp),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    MaterialButton(
        onClick = onClick,
        modifier = animatedPressModifier(modifier, interaction),
        enabled = enabled,
        shape = shape,
        interactionSource = interaction,
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 2.dp,
            pressedElevation = 0.dp,
            focusedElevation = 2.dp,
            hoveredElevation = 3.dp,
            disabledElevation = 0.dp,
        ),
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
fun AnimatedOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(15.dp),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    MaterialOutlinedButton(
        onClick = onClick,
        modifier = animatedPressModifier(modifier, interaction),
        enabled = enabled,
        shape = shape,
        interactionSource = interaction,
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
fun AnimatedTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    MaterialTextButton(
        onClick = onClick,
        modifier = animatedPressModifier(modifier, interaction),
        enabled = enabled,
        interactionSource = interaction,
        content = content,
    )
}
 
@Composable
fun AnimatedFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    MaterialFilterChip(
        selected = selected,
        onClick = onClick,
        modifier = animatedPressModifier(modifier, interaction),
        interactionSource = interaction,
        label = label,
    )
}

@Composable
fun StatusChip(text: String, tone: Tone = Tone.Neutral) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        Tone.Good -> Color(0xFF113E3D).copy(alpha = 0.9f) to Color(0xFF8BE4D8)
        Tone.Warn -> Color(0xFF47361C).copy(alpha = 0.9f) to Color(0xFFFFD28A)
        Tone.Bad -> Color(0xFF4B202B).copy(alpha = 0.9f) to Color(0xFFFFB8C0)
        Tone.Neutral -> scheme.surfaceVariant.copy(alpha = 0.9f) to scheme.onSurfaceVariant
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(999.dp),
        border = androidx.compose.foundation.BorderStroke(0.7.dp, Color.White.copy(alpha = 0.13f)),
    ) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
        )
    }
}

@Composable
fun MetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            maxLines = 2,
        )
    }
}

@Composable
fun VSpace(dp: Int) = Spacer(modifier = Modifier.height(dp.dp))
