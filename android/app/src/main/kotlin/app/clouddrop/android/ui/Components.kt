package app.clouddrop.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (title != null) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            content()
        }
    }
}

@Composable
fun StatusChip(text: String, tone: Tone = Tone.Neutral) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        Tone.Good -> scheme.secondaryContainer to scheme.onSecondaryContainer
        Tone.Warn -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        Tone.Bad -> scheme.errorContainer to scheme.onErrorContainer
        Tone.Neutral -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(color = bg, shape = RoundedCornerShape(999.dp)) {
        Text(
            text = text,
            color = fg,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
fun MetaRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun VSpace(dp: Int) = Spacer(modifier = Modifier.height(dp.dp))
