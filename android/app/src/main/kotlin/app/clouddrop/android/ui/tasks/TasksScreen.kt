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
import app.clouddrop.android.data.TaskProgress
import app.clouddrop.android.data.UploadTask
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import app.clouddrop.android.upload.UploadService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class TasksViewModel(app: android.app.Application) : androidx.lifecycle.AndroidViewModel(app) {

    data class State(
        val tasks: List<UploadTask> = emptyList(),
        val progress: Map<String, TaskProgress> = emptyMap(),
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            AppGraph.engine.progress.collect { map ->
                _state.update { it.copy(progress = map) }
            }
        }
        viewModelScope.launch {
            AppGraph.engine.changes.collect { refresh() }
        }
        refresh()
        viewModelScope.launch {
            // 进度条与速度需要持续刷新
            while (true) {
                delay(800)
                if (_state.value.progress.isNotEmpty()) refresh()
            }
        }
    }

    fun refresh() {
        _state.update { it.copy(tasks = AppGraph.db.allTasks()) }
    }

    fun pause(id: String) {
        AppGraph.engine.pause(id)
        refresh()
    }

    fun resume(id: String) {
        AppGraph.engine.resume(id)
        UploadService.start(getApplication())
        refresh()
    }

    fun cancel(id: String) {
        viewModelScope.launch {
            AppGraph.engine.cancel(id)
            refresh()
        }
    }

    fun pauseAll() {
        AppGraph.engine.pauseAll()
        refresh()
    }

    fun resumeAll() {
        AppGraph.engine.resumeAll()
        UploadService.start(getApplication())
        refresh()
    }

    fun retry(id: String) {
        AppGraph.engine.retry(id)
        UploadService.start(getApplication())
        refresh()
    }

    fun deleteRecord(id: String) {
        viewModelScope.launch {
            // 仅清理本机任务历史，不触碰已上传的云端文件或分享链接。
            AppGraph.db.deleteTask(id)
            refresh()
        }
    }

    fun clearFinished() {
        viewModelScope.launch {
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
    LaunchedEffect(Unit) { vm.refresh() }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text("上传任务", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = { vm.clearFinished() }) { Text("清空已结束") }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            OutlinedButton(onClick = { vm.pauseAll() }, modifier = Modifier.weight(1f)) { Text("全部暂停") }
            Button(onClick = { vm.resumeAll() }, modifier = Modifier.weight(1f)) { Text("全部继续") }
        }

        if (state.tasks.isEmpty()) {
            SectionCard {
                Text("没有上传任务", fontWeight = FontWeight.Medium)
                Text("从上传页选择文件后会出现在这里", style = MaterialTheme.typography.bodySmall)
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 118.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(state.tasks, key = { it.id }) { task ->
                val live = state.progress[task.id]
                val uploaded = live?.bytesUploaded ?: task.bytesUploaded
                val speed = live?.bytesPerSecond ?: 0L
                val ratio = if (task.sizeBytes > 0) (uploaded.toFloat() / task.sizeBytes).coerceIn(0f, 1f) else 0f

                SectionCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(task.displayName, fontWeight = FontWeight.SemiBold, maxLines = 2)
                            Text(
                                "${formatBytes(uploaded)} / ${formatBytes(task.sizeBytes)} · ${(ratio * 100).toInt()}%",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                    }
                    if (task.status == UploadTask.STATUS_UPLOADING && speed > 0) {
                        Text(
                            "速度 ${UploadService.formatSpeed(speed)}" + (
                                live?.etaSeconds?.let { " · 剩余 ${UploadService.formatDuration(it)}" } ?: ""
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (task.error != null) {
                        Text(task.error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
                                    OutlinedButton(onClick = { onCopy(task.shareUrl!!) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("复制链接") }
                                    OutlinedButton(onClick = { onOpen(task.shareUrl!!) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("打开分享页") }
                                }
                                Text(task.shareUrl!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            } else {
                                Text("分享链接未记录", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedButton(
                                onClick = { vm.deleteRecord(task.id) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("删除任务记录")
                            }
                            Text(
                                "只删除这条本机任务历史，不会删除已上传的云端文件或分享链接。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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
