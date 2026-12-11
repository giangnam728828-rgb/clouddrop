package app.clouddrop.android.ui.upload

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Surface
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
import app.clouddrop.android.ui.PageHeading
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        viewModelScope.launch(Dispatchers.IO) {
            val resolver = ctx.contentResolver
            var skipped = 0
            val added = ArrayList<Picked>(uris.size)
            for (uri in uris) {
                try {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // 某些 provider 不支持持久授权，仍可用当前会话权限上传
                }
                val picked = queryMeta(uri)
                if (picked == null) skipped++ else added.add(picked)
            }
            _state.update {
                it.copy(items = it.items + added, skipped = it.skipped + skipped, error = null)
            }
        }
    }

    fun addTree(treeUri: Uri) {
        val ctx = getApplication<Application>()
        try {
            ctx.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
        viewModelScope.launch(Dispatchers.IO) {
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

                withContext(Dispatchers.IO) {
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
                }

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
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .padding(bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextButton(onClick = onBack) { Text("← 返回") }
        PageHeading(
            title = "新建上传",
            subtitle = "选择内容，设置保存期限，然后开始传输。",
            eyebrow = "NEW TRANSFER",
        )

        SectionCard {
            Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Text("添加文件", style = MaterialTheme.typography.titleMedium)
                Text(
                    "支持单个文件、多个文件或整个文件夹。",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onPickFiles,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(15.dp),
                    ) { Text("选择文件") }
                    OutlinedButton(
                        onClick = onPickFolder,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(15.dp),
                    ) { Text("选择文件夹") }
                }
                if (state.skipped > 0) {
                    Text(
                        "已跳过 ${state.skipped} 个无法读取大小的文件。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.error,
                    )
                }
            }
        }

        if (state.items.isNotEmpty()) {
            SectionCard {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("已选择内容", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${state.items.size} 个文件 · ${formatBytes(state.items.sumOf { it.size })}",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { vm.clear() }) { Text("清空") }
                }
                state.items.take(40).forEachIndexed { index, item ->
                    if (index > 0) {
                        androidx.compose.material3.HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.7f))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            color = scheme.surfaceVariant,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                item.name.substringAfterLast('.', "FILE").take(4).uppercase(),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                            )
                            Text(
                                formatBytes(item.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { vm.removeAt(index) }) { Text("移除") }
                    }
                }
                if (state.items.size > 40) {
                    Text(
                        "还有 ${state.items.size - 40} 个文件未展开显示。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }

            if (state.items.size > 1) {
                SectionCard(title = "分享集合") {
                    OutlinedTextField(
                        value = state.groupName,
                        onValueChange = vm::setGroupName,
                        label = { Text("集合名称（可选）") },
                        singleLine = true,
                        shape = RoundedCornerShape(15.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "多个文件会使用同一条分享链接，接收者可单独下载，也可打包下载。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        SectionCard(title = "保存期限") {
            Text(
                "上传完成后，文件将在所选期限到期。",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                ExpiryChoice.entries.take(3).forEach { choice ->
                    FilterChip(
                        selected = state.expiry == choice,
                        onClick = { vm.setExpiry(choice) },
                        modifier = Modifier.weight(1f),
                        label = { Text(choice.label, maxLines = 1) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                ExpiryChoice.entries.drop(3).forEach { choice ->
                    FilterChip(
                        selected = state.expiry == choice,
                        onClick = {
                            if (choice == ExpiryChoice.Custom) {
                                customInput = state.customDays.toString()
                                showCustomDialog = true
                            } else {
                                vm.setExpiry(choice)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(choice.label, maxLines = 1) },
                    )
                }
            }
            val preview = vm.expiryMillis()
            Surface(
                color = scheme.surfaceVariant.copy(alpha = 0.72f),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(
                    if (preview == null) "永久保存 · 仅管理员手动删除后消失"
                    else "预计到期：${formatDate(preview)}",
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
        }

        state.error?.let { error ->
            SectionCard {
                Text(error, color = scheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }

        Button(
            onClick = { vm.start() },
            enabled = !state.busy && state.items.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(54.dp),
            shape = RoundedCornerShape(17.dp),
        ) {
            Text(if (state.busy) "正在创建任务…" else "开始上传（${state.items.size} 个）")
        }
        OutlinedButton(
            onClick = onGoTasks,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(15.dp),
        ) {
            Text("查看上传进度")
        }
    }

    if (showCustomDialog) {
        AlertDialog(
            onDismissRequest = { showCustomDialog = false },
            containerColor = scheme.surface,
            shape = RoundedCornerShape(25.dp),
            tonalElevation = 4.dp,
            title = { Text("自定义保存期限") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customInput,
                        onValueChange = { customInput = it.filter(Char::isDigit).take(4) },
                        label = { Text("天数（1-3650）") },
                        singleLine = true,
                        shape = RoundedCornerShape(15.dp),
                    )
                    Text("永久保存请直接选择「永久」。", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val days = (customInput.toIntOrNull() ?: 15).coerceIn(1, 3650)
                    vm.setCustomDays(days)
                    vm.setExpiry(ExpiryChoice.Custom)
                    showCustomDialog = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showCustomDialog = false }) { Text("取消") }
            },
        )
    }
}
