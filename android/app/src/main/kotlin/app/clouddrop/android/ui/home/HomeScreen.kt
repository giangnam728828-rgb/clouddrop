package app.clouddrop.android.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import kotlinx.coroutines.Job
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
            val logged = AppGraph.loggedIn
            val localPending = AppGraph.db.pendingCount()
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
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 品牌
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text("CloudDrop", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "大文件中转站 · 上传一次，链接直达",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.loading) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        }

        if (state.error != null) {
            SectionCard {
                Text("无法获取服务器数据", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                Text(state.error!!, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { vm.refresh() }) { Text("重试") }
            }
        }

        // 上传入口
        SectionCard(title = "开始上传") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onGoUpload, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  上传文件")
                }
                OutlinedButton(onClick = onGoUpload, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                    Text("上传文件夹")
                }
            }
            Text(
                "支持 ZIP / RAR / 7Z / PDF / DOCX / 图片 / 视频等任意格式，单文件可到 5TiB（受账号额度限制）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // 存储使用量
        val stats = state.stats
        SectionCard(title = "存储使用量") {
            if (stats == null) {
                Text(
                    if (state.loggedIn) "加载中…" else "未登录，请先在设置里登录管理员账号",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LinearProgressIndicator(
                    progress = { stats.percent },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatBytes(stats.usedBytes), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("上限 ${formatBytes(stats.limitBytes)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                MetaRow("已就绪文件", "${stats.readyFiles} 个")
                MetaRow("分享链接", "${stats.shareCount} 条")
                if (stats.percent > 0.9f) {
                    Text(
                        "空间快满了：请删除文件或到设置里调整额度，新上传会被拒绝。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        // 任务数量
        SectionCard(title = "上传任务") {
            val active = max(stats?.activeTasks ?: 0, state.localPending)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(if (active > 0) "进行中 $active 个" else "空闲", if (active > 0) Tone.Warn else Tone.Good)
                Text(
                    if (active > 0) "任务在后台运行，可在任务页暂停或取消" else "没有待上传的任务",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onGoTasks, modifier = Modifier.weight(1f)) { Text("查看任务") }
                OutlinedButton(onClick = onGoFiles, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.List, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("  文件管理")
                }
            }
        }

        // 最近上传
        SectionCard(title = "最近上传") {
            if (state.recent.isEmpty()) {
                Text("还没有上传记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                state.recent.forEach { file ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(file.name, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(formatBytes(file.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(formatDate(file.createdAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("·", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                formatRemaining(file.remainingMs, file.permanent),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // 系统状态
        SectionCard(title = "系统状态") {
            val health = state.health
            if (health == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusChip("服务器不可达", Tone.Bad)
                    Text("检查网络或服务器地址", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(if (health.ok) "服务正常" else "数据库异常", if (health.ok) Tone.Good else Tone.Bad)
                    StatusChip(if (health.r2 == "configured") "B2 已配置" else "B2 未配置", if (health.r2 == "configured") Tone.Good else Tone.Warn)
                }
                MetaRow("服务版本", health.version)
                MetaRow("数据库", health.db)
                MetaRow("运行模式", if (health.localMode) "本地开发模式" else "生产模式")
                if (!state.loggedIn) {
                    OutlinedButton(onClick = onGoSettings) { Text("去设置登录管理员") }
                }
            }
        }
    }
}
