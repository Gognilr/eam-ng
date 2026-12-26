package com.plant.eam.app.sync

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

enum class MobileSyncOutcome { COMPLETED, WAITING_FOR_AUTHENTICATION, BLOCKED, RETRY }

interface MobileSyncRuntimeOwner {
    fun runMobileSync(): MobileSyncOutcome

    fun continueMobileSyncAfterSuccess()

    fun stopMobileSyncUntilLogin()
}

/** 工作进程只读取应用内活动会话；令牌和业务数据不进入持久化任务参数。 */
class MobileSyncWorker(
    context: Context,
    parameters: WorkerParameters,
) : Worker(context, parameters) {
    override fun doWork(): Result {
        val runtime = applicationContext as? MobileSyncRuntimeOwner ?: return Result.failure()
        return when (runtime.runMobileSync()) {
            MobileSyncOutcome.COMPLETED -> {
                runtime.continueMobileSyncAfterSuccess()
                Result.success()
            }

            MobileSyncOutcome.WAITING_FOR_AUTHENTICATION -> {
                runtime.stopMobileSyncUntilLogin()
                Result.success()
            }

            MobileSyncOutcome.BLOCKED -> {
                Result.failure()
            }

            MobileSyncOutcome.RETRY -> {
                Result.retry()
            }
        }
    }
}
