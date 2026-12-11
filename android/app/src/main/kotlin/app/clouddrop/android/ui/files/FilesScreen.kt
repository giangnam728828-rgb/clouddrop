package app.clouddrop.android.ui.files

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import app.clouddrop.android.ui.AnimatedButton as Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import app.clouddrop.android.ui.AnimatedFilterChip as FilterChip
import androidx.compose.material3.MaterialTheme
import app.clouddrop.android.ui.AnimatedOutlinedButton as OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import app.clouddrop.android.ui.AnimatedTextButton as TextButton
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.viewModelScope
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.RemoteFile
import app.clouddrop.android.ui.MetaRow
import app.clouddrop.android.ui.PageHeading
import app.clouddrop.android.ui.SectionCard
import app.clouddrop.android.ui.StatusChip
import app.clouddrop.android.ui.Tone
import app.clouddrop.android.ui.formatBytes
import app.clouddrop.android.ui.formatDate
import app.clouddrop.android.ui.formatRemaining
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    private var loadJob: Job? = null

    fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            delay(320)
            loadFiles()
        }
    }

    fun setGroup(g: FileGroup) {
        _state.update { it.copy(group = g) }
    }

    fun setSort(s: FileSort) {
        _state.update { it.copy(sort = s) }
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            delay(80)
            loadFiles()
        }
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
        // Keep the previous list visible while refreshing; avoid a blank-screen
        // flash and let users continue browsing cached results.
        _state.update { it.copy(loading = true, error = null) }
        val request = _state.value
        try {
            AppGraph.api.refreshBaseUrl()
            val page = AppGraph.api.files(
                query = request.query,
                sort = request.sort.sort,
                order = request.sort.order,
                limit = 200,
            )
            val taskShares = withContext(Dispatchers.IO) {
                AppGraph.db.allTasks()
                    .mapNotNull { t -> t.fileId?.let { id -> if (t.shareUrl != null) id to t.shareUrl else null } }
                    .toMap()
            }
            val localShares = page.items.mapNotNull { file ->
                val url = file.collectionId?.let { AppGraph.settings.getShareUrl(it) } ?: taskShares[file.id]
                if (url != null) file.id to url else null
            }.toMap()
            _state.update { current ->
                // A slow earlier request must never overwrite a newer search/sort.
                if (current.query != request.query || current.sort != request.sort) {
                    current.copy(loading = false)
                } else {
                    current.copy(loading = false, files = page.items, shareUrls = localShares)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e.message ?: "加载文件失败") }
        }
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch { loadFiles() }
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
                withContext(Dispatchers.IO) {
                    AppGraph.db.updateShareForCollection(collectionId, url, share.token)
                    AppGraph.db.updateShareForFile(fileId, collectionId, url, share.token)
                }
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
                withContext(Dispatchers.IO) {
                    AppGraph.db.updateShareForCollection(collectionId, null, null)
                }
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
    // Do not fetch the 200-item cloud file page at app startup. Load only when
    // the user actually opens the library; re-entry also refreshes stale state.
    LaunchedEffect(vm) { vm.refresh() }
    var sortMenu by remember { mutableStateOf(false) }
    var expiryTarget by remember { mutableStateOf<RemoteFile?>(null) }
    // Reuse the filtered list during loading/progress/selection state updates.
    val visibleFiles = remember(state.files, state.group) { vm.visibleFiles() }
    val scheme = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PageHeading(
                title = "文件库",
                subtitle = "管理云端文件与分享链接",
                eyebrow = "YOUR LIBRARY",
                modifier = Modifier.weight(1f),
            )
            Box {
                TextButton(onClick = { sortMenu = true }) { Text("排序") }
                DropdownMenu(
                    expanded = sortMenu,
                    onDismissRequest = { sortMenu = false },
                    shape = RoundedCornerShape(19.dp),
                    containerColor = scheme.surface,
                    tonalElevation = 3.dp,
                    shadowElevation = 14.dp,
                    border = BorderStroke(0.8.dp, scheme.outlineVariant),
                ) {
                    FileSort.entries.forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            onClick = {
                                vm.setSort(s)
                                sortMenu = false
                            },
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "${visibleFiles.size} 个文件",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant,
            )
            TextButton(onClick = { vm.toggleSelectionMode() }) {
                Text(if (state.selectionMode) "完成选择" else "批量管理")
            }
        }

        OutlinedTextField(
            value = state.query,
            onValueChange = vm::setQuery,
            label = { Text("搜索文件名") },
            singleLine = true,
            shape = RoundedCornerShape(17.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            FileGroup.entries.forEach { group ->
                FilterChip(
                    selected = state.group == group,
                    onClick = { vm.setGroup(group) },
                    label = { Text(group.label, maxLines = 1) },
                )
            }
        }

        if (state.selectionMode) {
            SectionCard {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("已选择 ${state.selection.size} 个", fontWeight = FontWeight.SemiBold)
                        Text(
                            "可一次性删除选中的云端文件",
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { vm.deleteSelected() },
                        enabled = state.selection.isNotEmpty(),
                    ) { Text("删除所选") }
                }
            }
        }

        state.error?.let { error ->
            SectionCard {
                Text(error, color = scheme.error)
            }
        }
        state.message?.let { message ->
            SectionCard {
                Text(message, color = scheme.primary)
                TextButton(onClick = { vm.clearMessage() }) { Text("知道了") }
            }
        }

        when {
            state.loading && visibleFiles.isEmpty() -> {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.padding(end = 12.dp).size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Text("正在同步云端文件…", color = scheme.onSurfaceVariant)
                    }
                }
            }
            !state.loading && visibleFiles.isEmpty() -> {
                SectionCard {
                    Text(
                        if (state.query.isNotBlank()) "没有找到匹配的文件" else "这里还空着",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (state.query.isNotBlank()) "试试其他文件名或切换分类。" else "上传完成后，文件会自动出现在这里。",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(visibleFiles, key = { it.id }) { file ->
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
            containerColor = scheme.surface,
            shape = RoundedCornerShape(25.dp),
            tonalElevation = 4.dp,
            title = { Text("修改保存期限") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "当前：${formatRemaining(file.remainingMs, file.permanent)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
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
            confirmButton = {
                TextButton(onClick = { expiryTarget = null }) { Text("关闭") }
            },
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
    var menuExpanded by remember { mutableStateOf(false) }

    SectionCard(
        modifier = Modifier.clickable(enabled = selectionMode) { onSelect() },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                Checkbox(checked = selected, onCheckedChange = { onSelect() })
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    file.name,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    "${file.ext.uppercase().ifBlank { "文件" }} · ${formatBytes(file.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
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
            Box {
                TextButton(onClick = { menuExpanded = true }) { Text("更多") }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(19.dp),
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    tonalElevation = 3.dp,
                    shadowElevation = 14.dp,
                    border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)),
                ) {
                    if (shareUrl != null) {
                        DropdownMenuItem(
                            text = { Text("打开分享页") },
                            onClick = {
                                menuExpanded = false
                                onOpen(shareUrl)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("复制分享链接") },
                            onClick = {
                                menuExpanded = false
                                onCopy(shareUrl)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("下载文件") },
                        onClick = {
                            menuExpanded = false
                            onDownload()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("修改保存期限") },
                        onClick = {
                            menuExpanded = false
                            onChangeExpiry()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                when {
                                    restoringShare -> "正在生成分享链接…"
                                    file.collectionRevoked -> "重新启用分享"
                                    shareUrl == null -> "恢复分享链接"
                                    else -> "重新生成分享链接"
                                },
                            )
                        },
                        enabled = !restoringShare,
                        onClick = {
                            menuExpanded = false
                            onRestoreShare()
                        },
                    )
                    if (file.collectionId != null && !file.collectionRevoked) {
                        DropdownMenuItem(
                            text = { Text("撤销分享") },
                            onClick = {
                                menuExpanded = false
                                onRevoke()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (deleting) "正在删除…" else "删除云端文件",
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        enabled = !deleting,
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }

        MetaRow("上传日期", formatDate(file.createdAt))
        MetaRow("剩余时间", formatRemaining(file.remainingMs, file.permanent))

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (shareUrl != null) {
                OutlinedButton(
                    onClick = { onCopy(shareUrl) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("复制链接", maxLines = 1)
                }
            } else {
                Button(
                    onClick = onRestoreShare,
                    enabled = !restoringShare,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(if (restoringShare) "生成中…" else "恢复分享", maxLines = 1)
                }
            }
            OutlinedButton(
                onClick = onDownload,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("下载文件", maxLines = 1)
            }
        }

        if (file.collectionRevoked || shareUrl == null) {
            Text(
                if (file.collectionRevoked) {
                    "分享已撤销。重新启用会生成新链接，原链接将失效。"
                } else {
                    "当前没有可用的分享链接，可从「更多」恢复或重新生成。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
