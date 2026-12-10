package app.clouddrop.android.ui.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.RemoteFile
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class FileGroup(val label: String, val exts: Set<String>) {
    All("全部", emptySet()),
    Archive("压缩包", setOf("zip", "rar", "7z", "tar", "gz", "xz", "zst")),
    Document("文档", setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md")),
    Media("图片/视频", setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "mp4", "mov", "mkv", "webm", "avi")),
    Other("其他", emptySet()),
}

enum class FileSort(val label: String, val sort: String, val order: String) {
    Newest("最新上传", "created_at", "desc"),
    Oldest("最早上传", "created_at", "asc"),
    Largest("体积最大", "size_bytes", "desc"),
    Name("按名称", "name", "asc"),
}

class FilesViewModel : ViewModel() {

    data class State(
        val loading: Boolean = true,
        val files: List<RemoteFile> = emptyList(),
        val query: String = "",
        val group: FileGroup = FileGroup.All,
        val sort: FileSort = FileSort.Newest,
        val selectionMode: Boolean = false,
        val selection: Set<String> = emptySet(),
        val shareUrls: Map<String, String> = emptyMap(),
        val restoringShares: Set<String> = emptySet(),
        val deletingIds: Set<String> = emptySet(),
        val error: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        refresh()
    }

    fun setGroup(g: FileGroup) {
        _state.update { it.copy(group = g) }
    }

    fun setSort(s: FileSort) {
        _state.update { it.copy(sort = s) }
        refresh()
    }

    fun toggleSelectionMode() {
        _state.update { it.copy(selectionMode = !it.selectionMode, selection = emptySet()) }
    }

    fun toggleSelect(id: String) {
        _state.update { st ->
            val next = if (st.selection.contains(id)) st.selection - id else st.selection + id
            st.copy(selection = next)
        }
    }

    fun clearMessage() = _state.update { it.copy(message = null, error = null) }

    private suspend fun loadFiles() {
        _state.update { it.copy(loading = true, error = null) }
        try {
            AppGraph.api.refreshBaseUrl()
            val st = _state.value
            val page = AppGraph.api.files(query = st.query, sort = st.sort.sort, order = st.sort.order, limit = 200)
            val taskShares = AppGraph.db.allTasks()
                .mapNotNull { t -> t.fileId?.let { id -> if (t.shareUrl != null) id to t.shareUrl else null } }
                .toMap()
            val localShares = page.items.mapNotNull { file ->
                val url = file.collectionId?.let { AppGraph.settings.getShareUrl(it) } ?: taskShares[file.id]
                if (url != null) file.id to url else null
            }.toMap()
            _state.update { it.copy(loading = false, files = page.items, shareUrls = localShares) }
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.message ?: "加载文件失败") }
        }
    }

    fun refresh() {
        viewModelScope.launch { loadFiles() }
    }

    fun visibleFiles(): List<RemoteFile> {
        val st = _state.value
        val filtered = when (st.group) {
            FileGroup.All -> st.files
            FileGroup.Other -> st.files.filter { f -> f.ext.isBlank() || FileGroup.Archive.exts.contains(f.ext).not() && FileGroup.Document.exts.contains(f.ext).not() && FileGroup.Media.exts.contains(f.ext).not() }
            else -> st.files.filter { st.group.exts.contains(it.ext) }
        }
        return filtered
    }

    fun delete(id: String) {
        if (id in _state.value.deletingIds) return
        viewModelScope.launch {
            _state.update { it.copy(deletingIds = it.deletingIds + id, error = null) }
            try {
                AppGraph.api.deleteFile(id)
                // 服务端删除成功后先从当前列表立即移除，再后台同步一次。
                _state.update {
                    it.copy(
                        files = it.files.filterNot { file -> file.id == id },
                        shareUrls = it.shareUrls - id,
                        deletingIds = it.deletingIds - id,
                        message = "已删除",
                    )
                }
                loadFiles()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        deletingIds = it.deletingIds - id,
                        error = e.message ?: "删除失败",
                    )
                }
            }
        }
    }

    fun deleteSelected() {
        val ids = _state.value.selection.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(deletingIds = it.deletingIds + ids, error = null) }
            val failedIds = linkedSetOf<String>()
            for (id in ids) {
                try {
                    AppGraph.api.deleteFile(id)
                } catch (_: Exception) {
                    failedIds += id
                }
            }
            val deletedIds = ids.toSet() - failedIds
            _state.update {
                it.copy(
                    files = it.files.filterNot { file -> deletedIds.contains(file.id) },
                    shareUrls = it.shareUrls - deletedIds,
                    deletingIds = it.deletingIds - ids.toSet(),
                    selectionMode = false,
                    selection = emptySet(),
                    message = if (failedIds.isEmpty()) "已删除 ${ids.size} 个文件" else "有 ${failedIds.size} 个文件删除失败",
                )
            }
            loadFiles()
        }
    }

    fun restoreShareLink(file: RemoteFile) {
        val fileId = file.id
        if (fileId in _state.value.restoringShares) return
        viewModelScope.launch {
            _state.update { it.copy(restoringShares = it.restoringShares + fileId, error = null) }
            try {
                AppGraph.api.refreshBaseUrl()
                val share = AppGraph.api.restoreFileShare(fileId)
                val url = share.url ?: throw IllegalStateException("服务器没有返回新的分享链接")
                val collectionId = share.collectionId
                    ?: throw IllegalStateException("服务器没有返回分享集合 ID")
                AppGraph.settings.saveShareUrl(collectionId, url)
                AppGraph.db.updateShareForCollection(collectionId, url, share.token)
                AppGraph.db.updateShareForFile(fileId, collectionId, url, share.token)
                _state.update { current ->
                    val memberFiles = current.files.map { item ->
                        if (item.id == fileId || (file.collectionId != null && item.collectionId == file.collectionId)) {
                            item.copy(collectionId = collectionId, collectionRevoked = false, collectionStatus = "active")
                        } else item
                    }
                    val memberIds = memberFiles.filter { it.collectionId == collectionId }.map { it.id }
                    current.copy(
                        files = memberFiles,
                        shareUrls = current.shareUrls + memberIds.associateWith { url },
                        restoringShares = current.restoringShares - fileId,
                        message = "分享链接已恢复，新链接已经生成",
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        restoringShares = it.restoringShares - fileId,
                        error = e.message ?: "恢复分享链接失败",
                    )
                }
            }
        }
    }

    fun setExpiry(file: RemoteFile, days: Int?) {
        viewModelScope.launch {
            try {
                val expiresAt = days?.let { System.currentTimeMillis() + it * 24L * 3600L * 1000L }
                AppGraph.api.setExpiry(file.id, expiresAt)
                _state.update { it.copy(message = if (days == null) "已改为永久保存" else "已改为 $days 天后到期") }
                refresh()
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "修改失败") }
            }
        }
    }

    fun revokeShare(collectionId: String) {
        viewModelScope.launch {
            try {
                AppGraph.api.revokeShare(collectionId)
                AppGraph.settings.removeShareUrl(collectionId)
                AppGraph.db.updateShareForCollection(collectionId, null, null)
                _state.update { current ->
                    val memberIds = current.files.filter { it.collectionId == collectionId }.map { it.id }
                    current.copy(
                        shareUrls = current.shareUrls - memberIds,
                        message = "分享链接已撤销",
                    )
                }
                loadFiles()
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "撤销失败") }
            }
        }
    }
}

@Composable
fun FilesScreen(
    vm: FilesViewModel,
    onCopy: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val state by vm.state.collectAsState()
    var sortMenu by remember { mutableStateOf(false) }
    var expiryTarget by remember { mutableStateOf<RemoteFile?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // NavHost 可能保留已访问过的 tab 内容；LaunchedEffect(Unit) 只在首次进入时运行。
    // 监听当前 back-stack entry 的 ON_RESUME，确保每次切回“文件”页都会重新拉取云端列表。
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            vm.refresh()
        }
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("文件管理", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Row {
                TextButton(onClick = { sortMenu = true }) { Text(state.sort.label) }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    FileSort.entries.forEach { s ->
                        DropdownMenuItem(text = { Text(s.label) }, onClick = {
                            vm.setSort(s)
                            sortMenu = false
                        })
                    }
                }
                TextButton(onClick = { vm.toggleSelectionMode() }) {
                    Text(if (state.selectionMode) "退出多选" else "多选")
                }
            }
        }

        OutlinedTextField(
            value = state.query,
            onValueChange = vm::setQuery,
            label = { Text("搜索文件名") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            FileGroup.entries.forEach { g ->
                FilterChip(selected = state.group == g, onClick = { vm.setGroup(g) }, label = { Text(g.label) })
            }
        }

        if (state.selectionMode) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${state.selection.size} 个")
                Button(onClick = { vm.deleteSelected() }, enabled = state.selection.isNotEmpty()) { Text("删除所选") }
            }
        }

        state.error?.let {
            SectionCard { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        state.message?.let {
            SectionCard {
                Text(it, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = { vm.clearMessage() }) { Text("知道了") }
            }
        }

        if (state.loading) {
            Text("加载中…", modifier = Modifier.padding(16.dp))
        } else if (vm.visibleFiles().isEmpty()) {
            SectionCard {
                Text("没有文件", fontWeight = FontWeight.Medium)
                Text("上传成功后文件会出现在这里", style = MaterialTheme.typography.bodySmall)
            }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(vm.visibleFiles(), key = { it.id }) { file ->
                FileCard(
                    file = file,
                    shareUrl = state.shareUrls[file.id].takeUnless { file.collectionRevoked },
                    restoringShare = file.id in state.restoringShares,
                    deleting = file.id in state.deletingIds,
                    selectionMode = state.selectionMode,
                    selected = state.selection.contains(file.id),
                    onSelect = { vm.toggleSelect(file.id) },
                    onCopy = { url -> onCopy(url) },
                    onOpen = { url -> onOpenUrl(url) },
                    onDownload = { onOpenUrl(AppGraph.api.fileDownloadUrl(file.id)) },
                    onChangeExpiry = { expiryTarget = file },
                    onRestoreShare = { vm.restoreShareLink(file) },
                    onDelete = { vm.delete(file.id) },
                    onRevoke = { file.collectionId?.let { vm.revokeShare(it) } },
                )
            }
        }
    }

    expiryTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { expiryTarget = null },
            title = { Text("修改保存期限") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("当前：${formatRemaining(file.remainingMs, file.permanent)}", style = MaterialTheme.typography.bodySmall)
                    listOf(1 to "1 天", 7 to "7 天", 30 to "30 天", 90 to "90 天").forEach { (days, label) ->
                        TextButton(onClick = {
                            vm.setExpiry(file, days)
                            expiryTarget = null
                        }) { Text("改为 $label") }
                    }
                    TextButton(onClick = {
                        vm.setExpiry(file, null)
                        expiryTarget = null
                    }) { Text("改为永久保存") }
                }
            },
            confirmButton = { TextButton(onClick = { expiryTarget = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun FileCard(
    file: RemoteFile,
    shareUrl: String?,
    selectionMode: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onCopy: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDownload: () -> Unit,
    onChangeExpiry: () -> Unit,
    onRestoreShare: () -> Unit,
    restoringShare: Boolean,
    deleting: Boolean,
    onDelete: () -> Unit,
    onRevoke: () -> Unit,
) {
    SectionCard(
        modifier = Modifier.clickable(enabled = selectionMode) { onSelect() },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onSelect() })
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                Text(
                    "${file.ext.uppercase().ifBlank { "文件" }} · ${formatBytes(file.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusChip(
                text = when {
                    file.collectionRevoked -> "已撤销"
                    file.collectionId == null -> "无分享"
                    shareUrl == null -> "链接待恢复"
                    else -> "可分享"
                },
                tone = when {
                    file.collectionRevoked -> Tone.Bad
                    file.collectionId == null -> Tone.Neutral
                    shareUrl == null -> Tone.Warn
                    else -> Tone.Good
                },
            )
        }

        MetaRow("上传日期", formatDate(file.createdAt))
        MetaRow("剩余时间", formatRemaining(file.remainingMs, file.permanent))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            if (shareUrl != null) {
                OutlinedButton(onClick = { onCopy(shareUrl) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("复制链接", style = MaterialTheme.typography.labelLarge) }
                OutlinedButton(onClick = { onOpen(shareUrl) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("打开", style = MaterialTheme.typography.labelLarge) }
            }
            OutlinedButton(onClick = onDownload, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("下载", style = MaterialTheme.typography.labelLarge) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onChangeExpiry, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("改期限", style = MaterialTheme.typography.labelLarge) }
            if (file.collectionId != null && !file.collectionRevoked) {
                OutlinedButton(onClick = onRevoke, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) { Text("撤销分享", style = MaterialTheme.typography.labelLarge) }
            }
            OutlinedButton(
                onClick = onDelete,
                enabled = !deleting,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(if (deleting) "删除中…" else "删除", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
            }
        }
        OutlinedButton(
            onClick = onRestoreShare,
            enabled = !restoringShare,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
        ) {
            Text(
                when {
                    restoringShare -> "正在生成…"
                    file.collectionRevoked -> "重新启用分享"
                    file.collectionId == null -> "创建分享链接"
                    shareUrl == null -> "恢复分享链接"
                    else -> "重新生成分享链接"
                }
            )
        }
        if (shareUrl == null || file.collectionId != null) {
            val hint = when {
                file.collectionId == null -> "该文件没有可用的分享集合。"
                file.collectionRevoked -> "分享已撤销。重新启用会生成新链接，原链接将失效。"
                shareUrl == null -> "本机没有保存这个分享链接。可恢复生成新链接，文件无需重新上传。"
                else -> "需要更换链接时可重新生成；新链接生成后，旧链接将立即失效。"
            }
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
