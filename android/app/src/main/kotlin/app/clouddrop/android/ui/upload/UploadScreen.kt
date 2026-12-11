package app.clouddrop.android.ui.upload

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import app.clouddrop.android.ui.AnimatedButton as Button
import app.clouddrop.android.ui.AnimatedFilterChip as FilterChip
import androidx.compose.material3.MaterialTheme
import app.clouddrop.android.ui.AnimatedOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import app.clouddrop.android.ui.AnimatedTextButton as TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.UploadTask
import app.clouddrop.android.upload.PartPlan
import app.clouddrop.android.upload.UploadScheduler
import app.clouddrop.android.upload.UploadService
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatRemaining
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class ExpiryChoice(val label: String) {
    Day1("1 天"),
    Days7("7 天"),
    Days30("30 天"),
    Days90("90 天"),
    Permanent("永久"),
    Custom("自定义"),
}

class UploadViewModel(app: Application) : AndroidViewModel(app) {

    data class Picked(val uri: String, val name: String, val size: Long, val mime: String)

    data class State(
        val items: List<Picked> = emptyList(),
        val groupName: String = "",
        val expiry: ExpiryChoice = ExpiryChoice.Days7,
        val customDays: Int = 15,
        val busy: Boolean = false,
        val error: String? = null,
        val skipped: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _started = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val started: SharedFlow<Int> = _started.asSharedFlow()

    fun setExpiry(choice: ExpiryChoice) = _state.update { it.copy(expiry = choice, error = null) }
    fun setCustomDays(days: Int) = _state.update { it.copy(customDays = days.coerceIn(1, 3650)) }
    fun setGroupName(name: String) = _state.update { it.copy(groupName = name) }
    fun removeAt(index: Int) = _state.update { st -> st.copy(items = st.items.filterIndexed { i, _ -> i != index }) }
    fun clear() = _state.update { it.copy(items = emptyList(), error = null, skipped = 0) }

    fun addDocuments(uris: List<Uri>) {
        val ctx = getApplication<Application>()
        val resolver = ctx.contentResolver
        var skipped = 0
        val added = ArrayList<Picked>()
        for (uri in uris) {
            try {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // 某些 provider 不支持持久授权，仍可用当前会话权限上传
            }
            val picked = queryMeta(uri)
            if (picked == null) skipped++ else added.add(picked)
        }
        _state.update { it.copy(items = it.items + added, skipped = it.skipped + skipped, error = null) }
    }

    fun addTree(treeUri: Uri) {
        val ctx = getApplication<Application>()
        try {
            ctx.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            val root = DocumentFile.fromTreeUri(ctx, treeUri)
            if (root == null || !root.isDirectory) {
                _state.update { it.copy(busy = false, error = "无法读取所选文件夹") }
                return@launch
            }
            val collected = ArrayList<Picked>()
            var skipped = 0
            fun walk(dir: DocumentFile, depth: Int) {
                if (depth > 8 || collected.size >= MAX_FILES) return
                for (child in dir.listFiles()) {
                    if (collected.size >= MAX_FILES) return
                    if (child.isDirectory) {
                        walk(child, depth + 1)
                    } else {
                        val size = child.length()
                        val name = child.name ?: continue
                        val mime = child.type ?: "application/octet-stream"
                        if (size <= 0L) {
                            skipped++
                        } else {
                            collected.add(Picked(child.uri.toString(), name, size, mime))
                        }
                    }
                }
            }
            walk(root, 0)
            _state.update {
                it.copy(
                    busy = false,
                    items = it.items + collected,
                    skipped = it.skipped + skipped,
                    error = if (collected.size >= MAX_FILES) "文件夹文件过多，只加入了前 $MAX_FILES 个" else null,
                    groupName = it.groupName.ifBlank { root.name ?: "" },
                )
            }
        }
    }

    fun start() {
        val st = _state.value
        if (st.items.isEmpty()) {
            _state.update { it.copy(error = "请先选择文件") }
            return
        }
        if (!AppGraph.settings.isConfigured) {
            _state.update { it.copy(error = "请先在设置里填写服务器地址") }
            return
        }
        if (!AppGraph.loggedIn) {
            _state.update { it.copy(error = "请先在设置里登录管理员账号") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                AppGraph.api.refreshBaseUrl()
                val expiresAt = expiryMillis()
                var collectionId: String? = null
                var shareUrl: String? = null
                var shareToken: String? = null

                // 多文件 → 先建一个分享集合，所有文件挂同一个链接
                if (st.items.size > 1) {
                    val title = st.groupName.ifBlank { "CloudDrop 文件合集" }
                    val share = AppGraph.api.createShare(title, emptyList(), expiresAt)
                    collectionId = share.collectionId
                    shareUrl = share.url
                    shareToken = share.token
                    if (collectionId != null && shareUrl != null) {
                        AppGraph.settings.saveShareUrl(collectionId, shareUrl)
                    }
                }

                val now = System.currentTimeMillis()
                for (item in st.items) {
                    val plan = PartPlan.compute(item.size)
                    val taskId = UUID.randomUUID().toString()
                    AppGraph.db.insertTask(
                        UploadTask(
                            id = taskId,
                            uri = item.uri,
                            displayName = item.name,
                            sizeBytes = item.size,
                            mimeType = item.mime,
                            sessionId = null,
                            fileId = null,
                            partSize = plan.partSize,
                            totalParts = plan.totalParts,
                            status = UploadTask.STATUS_QUEUED,
                            bytesUploaded = 0,
                            expiresAt = expiresAt,
                            collectionId = collectionId,
                            shareToken = shareToken,
                            shareUrl = shareUrl,
                            error = null,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                }

                UploadScheduler.kickNow(getApplication())
                UploadService.start(getApplication())
                _state.update { it.copy(busy = false, items = emptyList(), groupName = "", error = null) }
                _started.tryEmit(st.items.size)
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message ?: "创建上传任务失败") }
            }
        }
    }

    fun expiryMillis(): Long? {
        val st = _state.value
        val days = when (st.expiry) {
            ExpiryChoice.Day1 -> 1L
            ExpiryChoice.Days7 -> 7L
            ExpiryChoice.Days30 -> 30L
            ExpiryChoice.Days90 -> 90L
            ExpiryChoice.Custom -> st.customDays.toLong()
            ExpiryChoice.Permanent -> return null
        }
        return System.currentTimeMillis() + days * 24L * 3600L * 1000L
    }

    private fun queryMeta(uri: Uri): Picked? {
        val resolver = getApplication<Application>().contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "未命名文件"
        var size = -1L
        try {
            resolver.query(uri, null, null, null, null)?.use { c ->
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) {
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        } catch (_: Exception) {
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        if (size <= 0L) return null
        return Picked(uri.toString(), name, size, mime)
    }

    companion object {
        private const val MAX_FILES = 500
    }
}

@Composable
fun UploadScreen(
    vm: UploadViewModel,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onGoTasks: () -> Unit,
    onBack: () -> Unit = {},
) {
    val state by vm.state.collectAsState()
    var showCustomDialog by remember { mutableStateOf(false) }
    var customInput by remember { mutableStateOf(state.customDays.toString()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← 返回") }
            Text("新建上传", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        SectionCard(title = "选择内容") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onPickFiles, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                    Text("选择文件")
                }
                OutlinedButton(onClick = onPickFolder, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                    Text("选择文件夹")
                }
            }
            Text(
                "可一次选多个文件；文件夹会展开其中的文件（最多 500 个）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.skipped > 0) {
                Text(
                    "有 ${state.skipped} 个文件无法读取大小，已跳过（可能是云盘占位文件）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (state.items.isNotEmpty()) {
            SectionCard(title = "已选 ${state.items.size} 个文件") {
                val total = state.items.sumOf { it.size }
                Text(
                    "合计 ${formatBytes(total)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                state.items.take(30).forEachIndexed { index, item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                            Text(
                                formatBytes(item.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { vm.removeAt(index) }) { Text("移除") }
                    }
                }
                if (state.items.size > 30) {
                    Text("…还有 ${state.items.size - 30} 个文件", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { vm.clear() }) { Text("清空全部") }
            }

            if (state.items.size > 1) {
                SectionCard(title = "分享集合名称") {
                    OutlinedTextField(
                        value = state.groupName,
                        onValueChange = vm::setGroupName,
                        label = { Text("集合名称（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "多个文件会挂在同一条分享链接下，接收者可单独下载，也能一键打包 ZIP64。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SectionCard(title = "保存期限") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExpiryChoice.entries.take(3).forEach { choice ->
                    FilterChip(
                        selected = state.expiry == choice,
                        onClick = { vm.setExpiry(choice) },
                        label = { Text(choice.label) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExpiryChoice.entries.drop(3).forEach { choice ->
                    FilterChip(
                        selected = state.expiry == choice,
                        onClick = {
                            if (choice == ExpiryChoice.Custom) showCustomDialog = true else vm.setExpiry(choice)
                        },
                        label = { Text(choice.label) },
                    )
                }
            }
            val preview = vm.expiryMillis()
            Text(
                if (preview == null) "文件永久保存，只有管理员手动删除才会消失" else "到期时间：${app.clouddrop.android.ui.formatDate(preview)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.error != null) {
            SectionCard {
                Text(state.error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }

        Button(
            onClick = { vm.start() },
            enabled = !state.busy && state.items.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(if (state.busy) "正在创建任务…" else "开始上传（${state.items.size} 个）")
        }
        OutlinedButton(onClick = onGoTasks, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
            Text("查看上传进度")
        }
    }

    if (showCustomDialog) {
        AlertDialog(
            onDismissRequest = { showCustomDialog = false },
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
            tonalElevation = 16.dp,
            title = { Text("自定义保存期限") },
            text = {
                Column {
                    OutlinedTextField(
                        value = customInput,
                        onValueChange = { customInput = it.filter { ch -> ch.isDigit() }.take(4) },
                        label = { Text("天数（1-3650）") },
                        singleLine = true,
                    )
                    Text("永久保存请选「永久」。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val days = customInput.toIntOrNull() ?: 15
                    vm.setCustomDays(days)
                    vm.setExpiry(ExpiryChoice.Custom)
                    showCustomDialog = false
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showCustomDialog = false }) { Text("取消") } },
        )
    }
}
