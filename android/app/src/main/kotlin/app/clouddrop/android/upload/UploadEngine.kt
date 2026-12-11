package app.clouddrop.android.upload

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import app.clouddrop.android.data.ApiClient
import app.clouddrop.android.data.ApiException
import app.clouddrop.android.data.AppSettings
import app.clouddrop.android.data.PartInfo
import app.clouddrop.android.data.TaskProgress
import app.clouddrop.android.data.UploadDb
import app.clouddrop.android.data.UploadPart
import app.clouddrop.android.data.UploadTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 分片上传引擎：断点续传 / 并发控制 / 暂停取消 / 失败重试。
 *
 * 关键约束：
 *  - 任何时刻都不把整个文件读进内存（按分片开 InputStream，边读边写 socket）
 *  - 每个成功分片的 partNumber + ETag 立刻落 SQLite，App 被杀也能续
 *  - 上传前先与服务端对账，只补真正缺失的分片
 */
private const val PROGRESS_EMIT_INTERVAL_MS = 100L

class UploadEngine(
    private val context: Context,
    private val db: UploadDb,
    private val api: ApiClient,
    private val settings: AppSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = ConcurrentHashMap.newKeySet<String>()
    // Compose only needs progress at human-visible cadence. Socket reads can arrive
    // much faster (one callback per buffer), so throttle map copies to 10 updates/sec/task.
    private val lastProgressEmitAt = ConcurrentHashMap<String, Long>()

    private val _progress = MutableStateFlow<Map<String, TaskProgress>>(emptyMap())
    val progress: StateFlow<Map<String, TaskProgress>> = _progress.asStateFlow()

    private val _changes = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val changes: SharedFlow<String> = _changes.asSharedFlow()

    fun isActive(taskId: String): Boolean = active.contains(taskId)

    fun activeCount(): Int = active.size

    // ---------------- 队列 ----------------

    suspend fun runQueue() {
        val tasks = db.tasksWithStatus(
            UploadTask.STATUS_QUEUED,
            UploadTask.STATUS_UPLOADING,
            UploadTask.STATUS_FAILED,
        )
        for (task in tasks) {
            val latest = db.getTask(task.id) ?: continue
            if (latest.status == UploadTask.STATUS_PAUSED || latest.status == UploadTask.STATUS_CANCELED) continue
            runTask(latest.id)
        }
    }

    suspend fun runTask(taskId: String) {
        if (!active.add(taskId)) return
        var lastError: String? = null
        try {
            var task = db.getTask(taskId) ?: return
            if (task.status == UploadTask.STATUS_CANCELED || task.status == UploadTask.STATUS_COMPLETED) return

            db.patchTask(
                taskId,
                ContentValues().apply {
                    put("status", UploadTask.STATUS_UPLOADING)
                    putNull("error")
                },
            )
            emitChange(taskId)

            // 1) 没有会话就建一个（服务端负责创建 R2 Multipart Upload）
            if (task.sessionId == null) {
                task = ensureSession(task)
            }
            val sessionId = task.sessionId ?: throw ApiException("NO_SESSION", "上传会话创建失败", 500)

            // 2) 与服务端对账：服务端的分片列表是唯一可信来源
            val remote = try {
                api.session(sessionId)
            } catch (e: ApiException) {
                if (e.status == 404) {
                    // 会话丢了（例如服务端清理），重置后重建
                    db.patchTask(taskId, ContentValues().apply { putNull("session_id") })
                    task = ensureSession(task.copy(sessionId = null))
                    api.session(task.sessionId!!)
                } else {
                    throw e
                }
            }
            if (remote.status == "aborted" || remote.status == "expired") {
                throw ApiException("SESSION_CLOSED", "上传会话已失效，请重新开始", 409)
            }

            val remoteParts = remote.uploadedParts.map { UploadPart(taskId, it.partNumber, it.etag, it.size) }
            db.replaceParts(taskId, remoteParts)
            var uploadedBytes = remoteParts.sumOf { it.sizeBytes }
            updateProgress(task, uploadedBytes, 0)
            db.patchTask(taskId, ContentValues().apply { put("bytes_uploaded", uploadedBytes) })

            // 3) 只补缺失分片
            val have = remoteParts.map { it.partNumber }.toHashSet()
            val missing = (1..task.totalParts).filter { it !in have }
            val concurrency = settings.parallelParts.coerceIn(1, 5)
            val startedAt = SystemClock.elapsedRealtime()
            val bytesAtStart = uploadedBytes

            var index = 0
            while (index < missing.size) {
                if (shouldStop(taskId)) return
                val batch = missing.subList(index, minOf(index + concurrency * 2, missing.size))
                index += batch.size

                val urls = api.presign(sessionId, batch)
                val urlMap = urls.associateBy { it.partNumber }
                val completed = ArrayList<PartInfo>(batch.size)

                for (chunk in batch.chunked(concurrency)) {
                    if (shouldStop(taskId)) return
                    val results = coroutineScope {
                        chunk.map { partNumber ->
                            async {
                                val url = urlMap[partNumber]?.url
                                    ?: throw ApiException("NO_PRESIGN", "分片 $partNumber 没拿到上传地址", 500)
                                uploadOnePart(task, partNumber, url) { delta ->
                                    uploadedBytes += delta
                                    val elapsedSec = ((SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L)) / 1000.0
                                    val speed = (((uploadedBytes - bytesAtStart) / elapsedSec)).toLong()
                                    updateProgress(task, uploadedBytes, speed)
                                }
                            }
                        }.awaitAll()
                    }
                    completed.addAll(results)
                }

                // 先上报服务端，再落本地；两边都成功才算这一批完成
                api.reportParts(sessionId, completed)
                completed.forEach { db.upsertPart(UploadPart(taskId, it.partNumber, it.etag, it.size)) }
                db.patchTask(taskId, ContentValues().apply { put("bytes_uploaded", uploadedBytes) })
            }

            // 4) 完成：提交完整分片清单，服务端会再用 ListParts 复核
            val allParts = db.partsOf(taskId).map { PartInfo(it.partNumber, it.etag, it.sizeBytes) }
            if (allParts.size != task.totalParts) {
                throw ApiException("PARTS_INCOMPLETE", "分片不完整：${allParts.size}/${task.totalParts}", 409)
            }
            val result = api.complete(sessionId, allParts, null)
            result.share?.let { share ->
                if (!share.collectionId.isNullOrBlank() && !share.url.isNullOrBlank()) {
                    settings.saveShareUrl(share.collectionId, share.url)
                }
            }
            db.patchTask(
                taskId,
                ContentValues().apply {
                    put("status", UploadTask.STATUS_COMPLETED)
                    put("bytes_uploaded", task.sizeBytes)
                    if (result.fileId.isNotBlank()) put("file_id", result.fileId)
                    result.share?.url?.let { put("share_url", it) }
                    result.share?.token?.let { put("share_token", it) }
                    result.share?.collectionId?.let { put("collection_id", it) }
                    putNull("error")
                },
            )
            emitChange(taskId)
        } catch (e: ApiException) {
            lastError = e.message
            val status = if (e.status == 401) UploadTask.STATUS_FAILED else UploadTask.STATUS_FAILED
            db.patchTask(
                taskId,
                ContentValues().apply {
                    put("status", status)
                    put("error", e.message)
                },
            )
            emitChange(taskId)
        } catch (e: IOException) {
            // 断网：暂停而不是失败，等网络恢复自动续
            db.patchTask(
                taskId,
                ContentValues().apply {
                    put("status", UploadTask.STATUS_PAUSED)
                    put("error", "网络中断，已暂停：${e.message ?: "连接失败"}")
                },
            )
            emitChange(taskId)
        } catch (e: Exception) {
            lastError = e.message
            db.patchTask(
                taskId,
                ContentValues().apply {
                    put("status", UploadTask.STATUS_FAILED)
                    put("error", e.message ?: "未知错误")
                },
            )
            emitChange(taskId)
        } finally {
            active.remove(taskId)
            lastProgressEmitAt.remove(taskId)
            _progress.update { it - taskId }
            lastError?.let { }
        }
    }

    private suspend fun ensureSession(task: UploadTask): UploadTask {
        val init = api.initUpload(
            fileName = task.displayName,
            mimeType = task.mimeType,
            sizeBytes = task.sizeBytes,
            expiresAt = task.expiresAt,
            collectionId = task.collectionId,
        )
        val updated = task.copy(
            sessionId = init.sessionId,
            fileId = init.fileId,
            partSize = init.partSize,
            totalParts = init.totalParts,
        )
        db.updateTask(updated)
        // The server creates the file row during init; notify the UI as soon as its ID is known.
        emitChange(task.id)
        return updated
    }

    private suspend fun uploadOnePart(
        task: UploadTask,
        partNumber: Int,
        url: String,
        onBytes: (Long) -> Unit,
    ): PartInfo {
        val offset = PartPlan.offsetOf(partNumber, task.partSize)
        val length = PartPlan.lengthOf(partNumber, task.partSize, task.sizeBytes)
        val body = UriPartBody(
            resolver = context.contentResolver,
            uri = Uri.parse(task.uri),
            offset = offset,
            length = length,
            contentType = task.mimeType.toMediaTypeOrNull(),
            onBytes = onBytes,
        )
        val etag = api.uploadPart(url, body)
        if (etag.isBlank()) throw ApiException("NO_ETAG", "存储端未返回 ETag（分片 $partNumber）", 502)
        return PartInfo(partNumber, etag, length)
    }

    /** 网络恢复后自动续传"因断网暂停"的任务；用户手动暂停的不动 */
    fun resumeNetworkPaused(): Int {
        val tasks = db.tasksWithStatus(UploadTask.STATUS_PAUSED)
            .filter { it.error?.contains("网络中断") == true }
        for (t in tasks) resume(t.id)
        return tasks.size
    }

    // ---------------- 控制 ----------------

    fun pause(taskId: String) {
        val task = db.getTask(taskId) ?: return
        if (task.status == UploadTask.STATUS_COMPLETED) return
        db.patchTask(
            taskId,
            ContentValues().apply {
                put("status", UploadTask.STATUS_PAUSED)
                put("error", null as String?)
            },
        )
        emitChange(taskId)
    }

    fun pauseAll() {
        val tasks = db.tasksWithStatus(UploadTask.STATUS_UPLOADING, UploadTask.STATUS_QUEUED)
        for (t in tasks) pause(t.id)
    }

    fun resume(taskId: String) {
        db.patchTask(
            taskId,
            ContentValues().apply {
                put("status", UploadTask.STATUS_QUEUED)
                put("error", null as String?)
            },
        )
        emitChange(taskId)
    }

    fun resumeAll() {
        val tasks = db.tasksWithStatus(UploadTask.STATUS_PAUSED, UploadTask.STATUS_FAILED)
        for (t in tasks) resume(t.id)
    }

    suspend fun cancel(taskId: String) {
        val task = db.getTask(taskId) ?: return
        pause(taskId)
        val sessionId = task.sessionId
        if (sessionId != null) {
            try {
                api.abort(sessionId)
            } catch (_: Exception) {
                // 服务端中止失败时，本地仍然删掉任务；服务端由清理任务兜底
            }
        }
        db.deleteTask(taskId)
        emitChange(taskId)
    }

    fun retry(taskId: String) = resume(taskId)

    // ---------------- 内部 ----------------

    private fun shouldStop(taskId: String): Boolean {
        val latest = db.getTask(taskId) ?: return true
        return latest.status == UploadTask.STATUS_PAUSED ||
            latest.status == UploadTask.STATUS_CANCELED ||
            latest.status == UploadTask.STATUS_COMPLETED
    }

    private fun emitChange(taskId: String) {
        _changes.tryEmit(taskId)
    }

    private fun updateProgress(task: UploadTask, uploaded: Long, speed: Long) {
        val now = SystemClock.elapsedRealtime()
        var shouldEmit = false
        lastProgressEmitAt.compute(task.id) { _, previous ->
            if (previous == null || now - previous >= PROGRESS_EMIT_INTERVAL_MS) {
                shouldEmit = true
                now
            } else {
                previous
            }
        }
        if (!shouldEmit) return

        _progress.update { current ->
            current + (
                task.id to TaskProgress(
                    taskId = task.id,
                    displayName = task.displayName,
                    bytesUploaded = uploaded.coerceAtMost(task.sizeBytes),
                    totalBytes = task.sizeBytes,
                    bytesPerSecond = speed,
                    status = UploadTask.STATUS_UPLOADING,
                )
                )
        }
    }

    /** 按分片区间流式读取 content URI，不整文件入内存 */
    private class UriPartBody(
        private val resolver: ContentResolver,
        private val uri: Uri,
        private val offset: Long,
        private val length: Long,
        private val contentType: MediaType?,
        private val onBytes: (Long) -> Unit,
    ) : RequestBody() {

        override fun contentType(): MediaType? = contentType

        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            val pfd = resolver.openFileDescriptor(uri, "r") ?: throw IOException("无法打开文件（$uri）")
            FileInputStream(pfd.fileDescriptor).use { fis ->
                var positioned = false
                if (offset > 0) {
                    try {
                        fis.channel.position(offset)
                        positioned = true
                    } catch (_: Exception) {
                        // 非 seekable 的 provider（云盘等）退化为顺序跳过
                    }
                    if (!positioned) skipFully(fis, offset)
                }
                val buffer = ByteArray(BUFFER_SIZE)
                var remaining = length
                while (remaining > 0L) {
                    if (Thread.currentThread().isInterrupted) throw IOException("上传已中断")
                    val want = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = fis.read(buffer, 0, want)
                    if (read <= 0) throw IOException("文件读取提前结束，仍缺 $remaining 字节")
                    sink.write(buffer, 0, read)
                    remaining -= read
                    onBytes(read.toLong())
                }
            }
        }

        private fun skipFully(input: InputStream, count: Long) {
            var remaining = count
            val discard = ByteArray(64 * 1024)
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped > 0) {
                    remaining -= skipped
                    continue
                }
                val read = input.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (read <= 0) throw IOException("无法定位到分片起点")
                remaining -= read
            }
        }

        companion object {
            private const val BUFFER_SIZE = 2 * 1024 * 1024
        }
    }
}
