package app.clouddrop.android.upload

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.clouddrop.android.data.UploadDb
import java.util.concurrent.TimeUnit

/**
 * 用 WorkManager 保证「App 被杀 / 手机重启 / 网络恢复」后仍能把没传完的任务接上。
 * 真正的传输在前台服务里做，这里只负责唤醒。
 */
class ResumeWorker(appContext: Context, params: WorkerParameters) : Worker(appContext, params) {
    override fun doWork(): Result {
        return try {
            val db = UploadDb(applicationContext)
            val pending = db.pendingCount()
            if (pending > 0) UploadService.start(applicationContext)
            Result.success()
        } catch (t: Throwable) {
            Result.retry()
        }
    }
}

object UploadScheduler {

    private const val PERIODIC_NAME = "clouddrop-resume-periodic"
    private const val ONCE_NAME = "clouddrop-resume-once"

    fun ensurePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<ResumeWorker>(15, TimeUnit.MINUTES)
            .setConstraints(networkConstraints())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** 有任务入队时立刻尝试一次（网络可用才跑） */
    fun kickNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<ResumeWorker>()
            .setConstraints(networkConstraints())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    private fun networkConstraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
}
