package app.clouddrop.android.data

/** 本地上传任务（持久化在 SQLite，App 重启后可恢复） */
data class UploadTask(
    val id: String,
    val uri: String,
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String,
    val sessionId: String?,
    val fileId: String?,
    val partSize: Long,
    val totalParts: Int,
    val status: String,
    val bytesUploaded: Long,
    val expiresAt: Long?,
    val collectionId: String?,
    val shareToken: String?,
    val shareUrl: String?,
    val error: String?,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val progress: Float
        get() = if (sizeBytes <= 0L) 0f else (bytesUploaded.toFloat() / sizeBytes.toFloat()).coerceIn(0f, 1f)

    val isFinished: Boolean get() = status == STATUS_COMPLETED || status == STATUS_CANCELED
    val canStart: Boolean get() = status == STATUS_QUEUED || status == STATUS_PAUSED || status == STATUS_FAILED

    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_UPLOADING = "uploading"
        const val STATUS_PAUSED = "paused"
        const val STATUS_FAILED = "failed"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_CANCELED = "canceled"
    }
}

data class UploadPart(
    val taskId: String,
    val partNumber: Int,
    val etag: String,
    val sizeBytes: Long,
)

data class TaskProgress(
    val taskId: String,
    val displayName: String,
    val bytesUploaded: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val status: String,
) {
    val progress: Float get() = if (totalBytes <= 0L) 0f else (bytesUploaded.toFloat() / totalBytes).coerceIn(0f, 1f)
    val etaSeconds: Long? get() = if (bytesPerSecond <= 0L || bytesUploaded >= totalBytes) null else (totalBytes - bytesUploaded) / bytesPerSecond
}
