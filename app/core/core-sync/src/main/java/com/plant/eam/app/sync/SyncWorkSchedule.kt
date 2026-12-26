package com.plant.eam.app.sync

import java.time.Duration

/** 持久化同步任务的调度端口，由 Android WorkManager 适配器实现。 */
interface PersistentSyncTaskQueue {
    fun enqueueImmediate()

    fun enqueueAfter(delay: Duration)
}

/** 在线成功后续排同步；登录、通知或用户操作可绕过延时间隔立即触发。 */
class SyncWorkSchedule(
    private val queue: PersistentSyncTaskQueue,
) {
    fun triggerImmediately() = queue.enqueueImmediate()

    fun afterSuccessfulRun() = queue.enqueueAfter(SUCCESSFUL_SYNC_INTERVAL)

    private companion object {
        val SUCCESSFUL_SYNC_INTERVAL: Duration = Duration.ofMinutes(5)
    }
}
