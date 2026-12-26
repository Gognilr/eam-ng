package com.plant.eam.app.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.util.concurrent.TimeUnit

/** Android 持久化任务适配器。同步只在联网时运行，不把身份或业务载荷写入 WorkManager Data。 */
class WorkManagerPersistentSyncTaskQueue(
    context: Context,
) : PersistentSyncTaskQueue {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun enqueueImmediate() {
        workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request(Duration.ZERO))
    }

    override fun enqueueAfter(delay: Duration) {
        require(!delay.isNegative && !delay.isZero) { "同步延时必须为正数" }
        workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request(delay))
    }

    fun cancel() {
        workManager.cancelUniqueWork(WORK_NAME)
    }

    private fun request(delay: Duration) =
        OneTimeWorkRequestBuilder<MobileSyncWorker>()
            .setConstraints(CONNECTED)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .addTag(WORK_TAG)
            .build()

    private companion object {
        const val WORK_NAME = "eam-mobile-sync"
        const val WORK_TAG = "eam-mobile-sync"
        val CONNECTED = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    }
}
