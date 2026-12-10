package app.clouddrop.android.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 上传任务的本地持久化。手写 SQLiteOpenHelper 而非 Room：
 * 少一层注解处理，构建更快、体积更小，本项目只有两张表。
 */
class UploadDb(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE tasks (
                id TEXT PRIMARY KEY,
                uri TEXT NOT NULL,
                display_name TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                mime_type TEXT NOT NULL,
                session_id TEXT,
                file_id TEXT,
                part_size INTEGER NOT NULL,
                total_parts INTEGER NOT NULL,
                status TEXT NOT NULL,
                bytes_uploaded INTEGER NOT NULL DEFAULT 0,
                expires_at INTEGER,
                collection_id TEXT,
                share_token TEXT,
                share_url TEXT,
                error TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE parts (
                task_id TEXT NOT NULL,
                part_number INTEGER NOT NULL,
                etag TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                PRIMARY KEY (task_id, part_number)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_tasks_status ON tasks(status, created_at DESC)")
        db.execSQL("CREATE INDEX idx_parts_task ON parts(task_id, part_number)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 为首个版本，后续升级在此追加
    }

    // ---------------- 任务 ----------------

    @Synchronized
    fun insertTask(task: UploadTask) {
        writableDatabase.insertWithOnConflict(TABLE_TASKS, null, toValues(task), SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun updateTask(task: UploadTask) {
        writableDatabase.update(TABLE_TASKS, toValues(task), "id = ?", arrayOf(task.id))
    }

    @Synchronized
    fun patchTask(id: String, values: ContentValues) {
        values.put("updated_at", System.currentTimeMillis())
        writableDatabase.update(TABLE_TASKS, values, "id = ?", arrayOf(id))
    }

    @Synchronized
    fun getTask(id: String): UploadTask? {
        readableDatabase.query(TABLE_TASKS, null, "id = ?", arrayOf(id), null, null, null).use { c ->
            return if (c.moveToFirst()) fromCursor(c) else null
        }
    }

    @Synchronized
    fun allTasks(): List<UploadTask> {
        readableDatabase.query(TABLE_TASKS, null, null, null, null, null, "created_at DESC").use { c ->
            val out = ArrayList<UploadTask>(c.count)
            while (c.moveToNext()) out.add(fromCursor(c))
            return out
        }
    }

    @Synchronized
    fun tasksWithStatus(vararg statuses: String): List<UploadTask> {
        if (statuses.isEmpty()) return emptyList()
        val placeholders = statuses.joinToString(",") { "?" }
        readableDatabase.query(TABLE_TASKS, null, "status IN ($placeholders)", statuses, null, null, "created_at ASC").use { c ->
            val out = ArrayList<UploadTask>(c.count)
            while (c.moveToNext()) out.add(fromCursor(c))
            return out
        }
    }

    @Synchronized
    fun deleteTask(id: String) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_PARTS, "task_id = ?", arrayOf(id))
            writableDatabase.delete(TABLE_TASKS, "id = ?", arrayOf(id))
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    @Synchronized
    fun updateShareForCollection(collectionId: String, url: String?, token: String?) {
        val values = ContentValues().apply {
            if (url == null) putNull("share_url") else put("share_url", url)
            if (token == null) putNull("share_token") else put("share_token", token)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update(TABLE_TASKS, values, "collection_id = ?", arrayOf(collectionId))
    }

    @Synchronized
    fun updateShareForFile(fileId: String, collectionId: String, url: String, token: String?) {
        val values = ContentValues().apply {
            put("collection_id", collectionId)
            put("share_url", url)
            if (token == null) putNull("share_token") else put("share_token", token)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.update(TABLE_TASKS, values, "file_id = ?", arrayOf(fileId))
    }

    @Synchronized
    fun clearFinished() {
        val ids = tasksWithStatus(UploadTask.STATUS_COMPLETED, UploadTask.STATUS_CANCELED).map { it.id }
        for (id in ids) deleteTask(id)
    }

    @Synchronized
    fun pendingCount(): Int {
        val statuses = arrayOf(
            UploadTask.STATUS_QUEUED,
            UploadTask.STATUS_UPLOADING,
            UploadTask.STATUS_PAUSED,
            UploadTask.STATUS_FAILED,
        )
        val placeholders = SqlParameterPlaceholders.inClause(statuses.size)
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM tasks WHERE status IN ($placeholders)",
            statuses,
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    // ---------------- 分片 ----------------

    @Synchronized
    fun upsertPart(part: UploadPart) {
        val v = ContentValues().apply {
            put("task_id", part.taskId)
            put("part_number", part.partNumber)
            put("etag", part.etag)
            put("size_bytes", part.sizeBytes)
        }
        writableDatabase.insertWithOnConflict(TABLE_PARTS, null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun replaceParts(taskId: String, parts: List<UploadPart>) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete(TABLE_PARTS, "task_id = ?", arrayOf(taskId))
            for (p in parts) {
                val v = ContentValues().apply {
                    put("task_id", p.taskId)
                    put("part_number", p.partNumber)
                    put("etag", p.etag)
                    put("size_bytes", p.sizeBytes)
                }
                writableDatabase.insertWithOnConflict(TABLE_PARTS, null, v, SQLiteDatabase.CONFLICT_REPLACE)
            }
            writableDatabase.setTransactionSuccessful()
        } finally {
            writableDatabase.endTransaction()
        }
    }

    @Synchronized
    fun partsOf(taskId: String): List<UploadPart> {
        readableDatabase.query(TABLE_PARTS, null, "task_id = ?", arrayOf(taskId), null, null, "part_number ASC").use { c ->
            val out = ArrayList<UploadPart>(c.count)
            while (c.moveToNext()) {
                out.add(
                    UploadPart(
                        taskId = c.getString(c.getColumnIndexOrThrow("task_id")),
                        partNumber = c.getInt(c.getColumnIndexOrThrow("part_number")),
                        etag = c.getString(c.getColumnIndexOrThrow("etag")),
                        sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
                    ),
                )
            }
            return out
        }
    }

    // ---------------- 映射 ----------------

    private fun toValues(t: UploadTask): ContentValues = ContentValues().apply {
        put("id", t.id)
        put("uri", t.uri)
        put("display_name", t.displayName)
        put("size_bytes", t.sizeBytes)
        put("mime_type", t.mimeType)
        put("session_id", t.sessionId)
        put("file_id", t.fileId)
        put("part_size", t.partSize)
        put("total_parts", t.totalParts)
        put("status", t.status)
        put("bytes_uploaded", t.bytesUploaded)
        if (t.expiresAt == null) putNull("expires_at") else put("expires_at", t.expiresAt)
        put("collection_id", t.collectionId)
        put("share_token", t.shareToken)
        put("share_url", t.shareUrl)
        put("error", t.error)
        put("created_at", t.createdAt)
        put("updated_at", t.updatedAt)
    }

    private fun fromCursor(c: android.database.Cursor): UploadTask {
        fun str(name: String): String? {
            val i = c.getColumnIndexOrThrow(name)
            return if (c.isNull(i)) null else c.getString(i)
        }

        fun long(name: String): Long? {
            val i = c.getColumnIndexOrThrow(name)
            return if (c.isNull(i)) null else c.getLong(i)
        }

        return UploadTask(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            uri = c.getString(c.getColumnIndexOrThrow("uri")),
            displayName = c.getString(c.getColumnIndexOrThrow("display_name")),
            sizeBytes = c.getLong(c.getColumnIndexOrThrow("size_bytes")),
            mimeType = c.getString(c.getColumnIndexOrThrow("mime_type")),
            sessionId = str("session_id"),
            fileId = str("file_id"),
            partSize = c.getLong(c.getColumnIndexOrThrow("part_size")),
            totalParts = c.getInt(c.getColumnIndexOrThrow("total_parts")),
            status = c.getString(c.getColumnIndexOrThrow("status")),
            bytesUploaded = c.getLong(c.getColumnIndexOrThrow("bytes_uploaded")),
            expiresAt = long("expires_at"),
            collectionId = str("collection_id"),
            shareToken = str("share_token"),
            shareUrl = str("share_url"),
            error = str("error"),
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
            updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
        )
    }

    companion object {
        private const val DB_NAME = "clouddrop.db"
        private const val DB_VERSION = 1
        private const val TABLE_TASKS = "tasks"
        private const val TABLE_PARTS = "parts"
    }
}
