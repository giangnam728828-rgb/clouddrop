package app.clouddrop.android.upload

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.clouddrop.android.MainActivity
import app.clouddrop.android.R
import app.clouddrop.android.data.AppGraph
import app.clouddrop.android.data.TaskProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 后台上传服务：dataSync 类型前台服务 + 常驻通知（真实进度 / 速度 / 剩余时间）。
 */
class UploadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var workJob: Job? = null
    private var notificationJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                AppGraph.engine.pauseAll()
                stopSelfSafely()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                AppGraph.engine.pauseAll()
                stopSelfSafely()
                return START_NOT_STICKY
            }
            else -> Unit
        }

        startForegroundCompat(buildInitialNotification())
        startWork()
        return START_STICKY
    }

    private fun startWork() {
        if (workJob?.isActive == true) return

        notificationJob = scope.launch {
            AppGraph.engine.progress.collect { map -> updateNotification(map) }
        }

        workJob = scope.launch {
            try {
                AppGraph.engine.runQueue()
            } finally {
                val left = AppGraph.db.tasksWithStatus(
                    app.clouddrop.android.data.UploadTask.STATUS_QUEUED,
                    app.clouddrop.android.data.UploadTask.STATUS_UPLOADING,
                    app.clouddrop.android.data.UploadTask.STATUS_FAILED,
                )
                if (left.isEmpty()) {
                    notifyIdle()
                    stopSelfSafely()
                }
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopSelfSafely() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun updateNotification(map: Map<String, TaskProgress>) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (map.isEmpty()) {
            notifyIdle()
            return
        }
        val first = map.values.first()
        val totalCount = map.size
        val title = if (totalCount > 1) {
            "正在上传 ${totalCount} 个文件"
        } else {
            "正在上传：${first.displayName}"
        }
        val percent = (first.progress * 100).toInt().coerceIn(0, 100)
        val speed = formatSpeed(first.bytesPerSecond)
        val eta = first.etaSeconds?.let { " · 剩余 ${formatDuration(it)}" } ?: ""
        val text = "$percent% · $speed$eta"

        val builder = baseBuilder()
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent, false)
            .setOngoing(true)
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private fun notifyIdle() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            NOTIFICATION_ID,
            baseBuilder()
                .setContentTitle(getString(R.string.upload_notification_title))
                .setContentText("上传完成，点按回到 CloudDrop")
                .setOngoing(false)
                .build(),
        )
    }

    private fun buildInitialNotification(): Notification = baseBuilder()
        .setContentTitle(getString(R.string.upload_notification_title))
        .setContentText("准备中…")
        .setProgress(0, 0, true)
        .setOngoing(true)
        .build()

    private fun baseBuilder(): NotificationCompat.Builder {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, UploadService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "全部暂停", pauseIntent)
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.upload_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.upload_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        notificationJob?.cancel()
        workJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "clouddrop_upload"
        const val NOTIFICATION_ID = 1001
        const val ACTION_PAUSE_ALL = "app.clouddrop.android.PAUSE_ALL"
        const val ACTION_STOP = "app.clouddrop.android.STOP"

        fun start(context: Context) {
            val intent = Intent(context, UploadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun pauseAll(context: Context) {
            context.startService(Intent(context, UploadService::class.java).setAction(ACTION_PAUSE_ALL))
        }

        fun formatSpeed(bytesPerSecond: Long): String {
            if (bytesPerSecond <= 0) return "—"
            val units = arrayOf("B/s", "KB/s", "MB/s", "GB/s")
            var value = bytesPerSecond.toDouble()
            var i = 0
            while (value >= 1024 && i < units.size - 1) {
                value /= 1024
                i++
            }
            return if (value >= 100 || i == 0) "${value.toInt()} ${units[i]}" else String.format("%.1f %s", value, units[i])
        }

        fun formatDuration(seconds: Long): String {
            if (seconds < 60) return "${seconds} 秒"
            val min = seconds / 60
            if (min < 60) return "${min} 分"
            val hour = min / 60
            if (hour < 24) return "${hour} 小时 ${min % 60} 分"
            return "${hour / 24} 天 ${hour % 24} 小时"
        }
    }
}
