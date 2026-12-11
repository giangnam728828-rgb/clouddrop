package app.clouddrop.android.ui.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import app.clouddrop.android.ui.AnimatedButton as Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import app.clouddrop.android.ui.AnimatedOutlinedButton as OutlinedButton
import androidx.compose.material3.Text
import app.clouddrop.android.ui.AnimatedTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.UploadTask
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.MetricTile
import app.clouddrop.android.ui.PageHeading
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import app.clouddrop.android.upload.UploadService
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class TasksViewModel(app: android.app.Application) : androidx.lifecycle.AndroidViewModel(app) {

    data class State(
        val tasks: List<UploadTask> = emptyList(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var refreshJob: Job? = null

    // SQLite reads run on IO, never on the main thread. Refreshes are coalesced so
    // several status events cannot queue redundant full-table reads.
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val tasks = withContext(Dispatchers.IO) { AppGraph.db.allTasks() }
            _state.update { it.copy(tasks = tasks) }
        }
    }

    fun pause(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.engine.pause(id)
            refresh()
        }
    }

    fun resume(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.engine.resume(id)
            UploadService.start(getApplication())
            refresh()
        }
    }

    fun cancel(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.engine.cancel(id)
            refresh()
        }
    }

    fun pauseAll() {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.engine.pauseAll()
            refresh()
        }
    }

    fun resumeAll() {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.engine.resumeAll()
            UploadService.start(getApplication())
            refresh()
        }
    }

    fun retry(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.engine.retry(id)
            UploadService.start(getApplication())
            refresh()
        }
    }

    fun deleteRecord(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // 仅清理本机任务历史，不触碰已上传的云端文件或分享链接。
            AppGraph.db.deleteTask(id)
            refresh()
        }
    }

    fun clearFinished() {
        viewModelScope.launch(Dispatchers.IO) {
            AppGraph.db.clearFinished()
            refresh()
        }
    }
}

@Composable
fun TasksScreen(
    vm: TasksViewModel,
    appContext: android.content.Context,
    onCopy: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    val state by vm.state.collectAsState()
    // This collector exists only while the task page is on screen. Hidden routes
    // no longer keep a background DB refresh loop alive.
    LaunchedEffect(vm) {
        vm.refresh()
        AppGraph.engine.changes.collect { vm.refresh() }
    }
    // UploadEngine can report every small socket read. Sample its StateFlow at a
    // bounded UI cadence so progress remains smooth without recomposing per buffer.
    val liveProgress by produceState(initialValue = AppGraph.engine.progress.value) {
        while (true) {
            val latest = AppGraph.engine.progress.value
            if (latest != value) value = latest
            delay(if (latest.isEmpty()) 400L else 100L)
        }
    }

    val running = state.tasks.count { it.status == UploadTask.STATUS_UPLOADING }
    val waiting = state.tasks.count { it.status == UploadTask.STATUS_QUEUED || it.status == UploadTask.STATUS_PAUSED }
    val completed = state.tasks.count { it.status == UploadTask.STATUS_COMPLETED }
    val failed = state.tasks.count { it.status == UploadTask.STATUS_FAILED }
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            PageHeading(
                title = "上传任务",
                subtitle = "实时查看进度，管理后台传输",
                eyebrow = "TRANSFER ACTIVITY",
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { vm.clearFinished() }) { Text("清理记录") }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            MetricTile(
                label = "上传中",
                value = running.toString(),
                detail = "正在传输",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                label = "等待处理",
                value = waiting.toString(),
                detail = "排队 / 暂停",
                modifier = Modifier.weight(1f),
            )
            MetricTile(
                label = "已完成",
                value = completed.toString(),
                detail = if (failed > 0) "$failed 个失败" else "全部正常",
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = { vm.pauseAll() },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(15.dp),
            ) { Text("全部暂停") }
            Button(
                onClick = { vm.resumeAll() },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(15.dp),
            ) { Text("全部继续") }
        }

        if (state.tasks.isEmpty()) {
            SectionCard {
                Text("目前没有上传任务", style = MaterialTheme.typography.titleMedium)
                Text(
                    "开始上传后，进度、速度和分享链接会显示在这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.tasks, key = { it.id }) { task ->
                val live = liveProgress[task.id]
                val uploaded = live?.bytesUploaded ?: task.bytesUploaded
                val speed = live?.bytesPerSecond ?: 0L
                val ratio = if (task.sizeBytes > 0) {
                    (uploaded.toFloat() / task.sizeBytes).coerceIn(0f, 1f)
                } else 0f

                SectionCard {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                task.displayName,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                            )
                            Text(
                                "${formatBytes(task.sizeBytes)} · ${(ratio * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        StatusChip(
                            text = when (task.status) {
                                UploadTask.STATUS_UPLOADING -> "上传中"
                                UploadTask.STATUS_QUEUED -> "排队中"
                                UploadTask.STATUS_PAUSED -> "已暂停"
                                UploadTask.STATUS_FAILED -> "失败"
                                UploadTask.STATUS_COMPLETED -> "已完成"
                                UploadTask.STATUS_CANCELED -> "已取消"
                                else -> task.status
                            },
                            tone = when (task.status) {
                                UploadTask.STATUS_UPLOADING -> Tone.Warn
                                UploadTask.STATUS_COMPLETED -> Tone.Good
                                UploadTask.STATUS_FAILED -> Tone.Bad
                                else -> Tone.Neutral
                            },
                        )
                    }

                    if (task.status != UploadTask.STATUS_COMPLETED) {
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                            color = scheme.primary,
                            trackColor = scheme.surfaceVariant,
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { 1f },
                            modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
                            color = scheme.tertiary,
                            trackColor = scheme.surfaceVariant,
                        )
                    }

                    if (task.status == UploadTask.STATUS_UPLOADING && speed > 0) {
                        Text(
                            "速度 ${UploadService.formatSpeed(speed)}" +
                                (live?.etaSeconds?.let { " · 预计剩余 ${UploadService.formatDuration(it)}" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.primary,
                        )
                    }

                    if (task.error != null) {
                        Text(task.error!!, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                    }

                    if (task.totalParts > 0) {
                        MetaRow("分片", "每片 ${formatBytes(task.partSize)} · 共 ${task.totalParts} 片")
                    }
                    MetaRow("保存期限", formatRemaining(task.expiresAt?.minus(System.currentTimeMillis()), task.expiresAt == null))
                    MetaRow("创建时间", formatDate(task.createdAt))

                    when (task.status) {
                        UploadTask.STATUS_COMPLETED -> {
                            if (task.shareUrl != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = { onCopy(task.shareUrl!!) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(13.dp),
                                    ) { Text("复制链接") }
                                    OutlinedButton(
                                        onClick = { onOpen(task.shareUrl!!) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(13.dp),
                                    ) { Text("打开分享页") }
                                }
                                Text(
                                    task.shareUrl!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.primary,
                                )
                            } else {
                                Text("分享链接未记录", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                            OutlinedButton(
                                onClick = { vm.deleteRecord(task.id) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(13.dp),
                            ) { Text("删除本机任务记录") }
                        }
                        UploadTask.STATUS_FAILED -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.retry(task.id) }, modifier = Modifier.weight(1f)) { Text("重试") }
                                OutlinedButton(onClick = { vm.cancel(task.id) }, modifier = Modifier.weight(1f)) { Text("取消") }
                            }
                        }
                        UploadTask.STATUS_PAUSED -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { vm.resume(task.id) }, modifier = Modifier.weight(1f)) { Text("继续") }
                                OutlinedButton(onClick = { vm.cancel(task.id) }, modifier = Modifier.weight(1f)) { Text("取消") }
                            }
                        }
                        UploadTask.STATUS_UPLOADING, UploadTask.STATUS_QUEUED -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { vm.pause(task.id) }, modifier = Modifier.weight(1f)) { Text("暂停") }
                                OutlinedButton(onClick = { vm.cancel(task.id) }, modifier = Modifier.weight(1f)) { Text("取消") }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
}
