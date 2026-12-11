package app.clouddrop.android.ui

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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Offset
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

private val dateFormatter = ThreadLocal.withInitial {
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
}

fun formatDate(ms: Long): String {
    if (ms <= 0) return "—"
    return dateFormatter.get().format(java.util.Date(ms))
}

/**
 * Quiet page canvas. Floating controls own the liquid-glass material;
 * content remains an opaque, readable layer below it.
 */
@Composable
fun GlassPageBackground(content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val backgroundBrush = remember(scheme.background, scheme.surfaceVariant) {
        Brush.verticalGradient(
            listOf(
                scheme.background,
                scheme.background.copy(alpha = 0.97f),
                scheme.surfaceVariant.copy(alpha = 0.42f),
            ),
        )
    }
    val glowColors = remember(scheme.tertiary) {
        listOf(
            scheme.tertiary.copy(alpha = 0.095f),
            scheme.tertiary.copy(alpha = 0.025f),
            Color.Transparent,
        )
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush),
    ) {
        // Cache the radial brush for the current size/theme. The old Canvas allocated
        // a new colors list and Brush on every redraw, including every scroll frame.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val glow = Offset(size.width * 0.88f, size.height * 0.08f)
                    val radius = size.maxDimension * 0.56f
                    val glowBrush = Brush.radialGradient(
                        colors = glowColors,
                        center = glow,
                        radius = radius,
                    )
                    onDrawBehind {
                        drawCircle(
                            brush = glowBrush,
                            radius = radius,
                            center = glow,
                        )
                    }
                },
        )
        content()
    }
}

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = remember { RoundedCornerShape(21.dp) }
    Card(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = 2.dp,
                shape = shape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = 0.045f),
                spotColor = Color.Black.copy(alpha = 0.055f),
            )
            .border(
                width = 0.8.dp,
                color = scheme.outlineVariant.copy(alpha = 0.72f),
                shape = shape,
            ),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = scheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 17.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
            content = {
                if (title != null) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.onSurface,
                    )
                }
                content()
            },
        )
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
        Tone.Good -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        Tone.Warn -> scheme.secondaryContainer to scheme.onSecondaryContainer
        Tone.Bad -> scheme.errorContainer to scheme.onErrorContainer
        Tone.Neutral -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(999.dp),
        border = androidx.compose.foundation.BorderStroke(
            0.7.dp,
            scheme.outlineVariant.copy(alpha = 0.8f),
        ),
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


@Composable
fun PageHeading(
    title: String,
    subtitle: String? = null,
    eyebrow: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!eyebrow.isNullOrBlank()) {
            Text(
                eyebrow.uppercase(Locale.ROOT),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun MetricTile(
    label: String,
    value: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        color = scheme.surface,
        shape = RoundedCornerShape(18.dp),
        border = androidx.compose.foundation.BorderStroke(0.8.dp, scheme.outlineVariant.copy(alpha = 0.78f)),
        shadowElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, color = scheme.onSurface, fontWeight = FontWeight.Bold)
            if (!detail.isNullOrBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}
