package app.clouddrop.android.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.List
import app.clouddrop.android.ui.AnimatedButton as Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import app.clouddrop.android.ui.AnimatedOutlinedButton as OutlinedButton
import app.clouddrop.android.ui.AnimatedTextButton as TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.Health
import app.clouddrop.android.data.RemoteFile
import app.clouddrop.android.data.Stats
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.MetricTile
import app.clouddrop.android.ui.PageHeading
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.max

class HomeViewModel : ViewModel() {

    data class State(
        val loading: Boolean = true,
        val loggedIn: Boolean = false,
        val stats: Stats? = null,
        val health: Health? = null,
        val recent: List<RemoteFile> = emptyList(),
        val localPending: Int = 0,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val health = runCatching { AppGraph.api.health() }.getOrNull()
            val logged = withContext(Dispatchers.IO) { AppGraph.loggedIn }
            val localPending = withContext(Dispatchers.IO) { AppGraph.db.pendingCount() }
            if (!logged) {
                _state.update {
                    it.copy(loading = false, loggedIn = false, health = health, localPending = localPending)
                }
                return@launch
            }
            try {
                val stats = AppGraph.api.stats()
                val page = AppGraph.api.files(limit = 3)
                _state.update {
                    it.copy(
                        loading = false,
                        loggedIn = true,
                        health = health,
                        stats = stats,
                        recent = page.items,
                        localPending = localPending,
                        error = null,
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        loggedIn = true,
                        health = health,
                        localPending = localPending,
                        error = e.message ?: "连接服务器失败",
                    )
                }
            }
        }
    }
}

@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onGoUpload: () -> Unit,
    onGoFiles: () -> Unit,
    onGoTasks: () -> Unit,
    onGoSettings: () -> Unit,
) {
    val state by vm.state.collectAsState()
    LaunchedEffect(Unit) { vm.refresh() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp)
            .padding(bottom = 126.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                PageHeading(
                    title = "CloudDrop",
                    subtitle = "把大文件，轻松送到云端。",
                    eyebrow = "YOUR PRIVATE CLOUD",
                )
            }
            if (state.loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                StatusChip(
                    if (state.health?.ok == true) "服务在线" else "连接状态",
                    if (state.health?.ok == true) Tone.Good else Tone.Neutral,
                )
            }
        }

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "文件中转，从这里开始",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "选择文件或整个文件夹，上传完成后即可生成分享链接。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onGoUpload,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  开始上传")
                    }
                    OutlinedButton(
                        onClick = onGoFiles,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Icon(Icons.Filled.List, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  文件库")
                    }
                }
            }
        }

        Text(
            "云端概览",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )

        val stats = state.stats
        if (stats == null) {
            SectionCard {
                Text(
                    if (state.loggedIn) "正在同步云端数据…" else "登录管理员账号后，可查看实时空间和文件数据。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!state.loggedIn) {
                    OutlinedButton(onClick = onGoSettings, modifier = Modifier.fillMaxWidth()) {
                        Text("前往设置")
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricTile(
                    label = "空间使用",
                    value = "${(stats.percent * 100).toInt()}%",
                    detail = "${formatBytes(stats.usedBytes)} / ${formatBytes(stats.limitBytes)}",
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = "云端文件",
                    value = stats.readyFiles.toString(),
                    detail = "个已就绪文件",
                    modifier = Modifier.weight(1f),
                )
            }
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("存储空间", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${formatBytes(stats.usedBytes)} 已使用",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "上限 ${formatBytes(stats.limitBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LinearProgressIndicator(
                    progress = { stats.percent.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 3.dp),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                if (stats.percent > 0.9f) {
                    Text(
                        "空间快满了，请清理文件或调整额度。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        val active = max(stats?.activeTasks ?: 0, state.localPending)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MetricTile(
                label = "正在处理",
                value = active.toString(),
                detail = if (active > 0) "个待处理任务" else "当前空闲",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                label = "分享链接",
                value = (stats?.shareCount ?: 0).toString(),
                detail = "条可用链接",
                modifier = Modifier.weight(1f),
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "最近上传",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            TextButton(onClick = onGoFiles) { Text("查看全部") }
        }
        SectionCard {
            if (state.recent.isEmpty()) {
                Text("还没有上传记录", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "上传成功后，文件会显示在这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                state.recent.forEachIndexed { index, file ->
                    if (index > 0) {
                        androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            file.name,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                        )
                        Text(
                            "${formatBytes(file.sizeBytes)} · ${formatDate(file.createdAt)} · ${formatRemaining(file.remainingMs, file.permanent)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
            }
        }

        if (state.error != null) {
            SectionCard {
                Text("同步遇到问题", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                Text(state.error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { vm.refresh() }) { Text("重新同步") }
            }
        }

        SectionCard(title = "运行状态") {
            val health = state.health
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(
                    if (health?.ok == true) "服务正常" else "服务未连接",
                    if (health?.ok == true) Tone.Good else Tone.Warn,
                )
                if (health != null) {
                    StatusChip(
                        if (health.r2 == "configured") "存储已配置" else "存储未配置",
                        if (health.r2 == "configured") Tone.Good else Tone.Warn,
                    )
                }
            }
            if (health != null) {
                MetaRow("服务版本", health.version)
                MetaRow("数据库", health.db)
            }
            if (!state.loggedIn) {
                OutlinedButton(onClick = onGoSettings, modifier = Modifier.fillMaxWidth()) {
                    Text("登录管理员账号")
                }
            }
            OutlinedButton(onClick = onGoTasks, modifier = Modifier.fillMaxWidth()) {
                Text("查看上传任务")
            }
        }
    }
}
