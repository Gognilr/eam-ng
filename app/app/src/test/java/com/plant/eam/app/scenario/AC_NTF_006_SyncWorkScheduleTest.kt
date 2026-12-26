@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.PersistentSyncTaskQueue
import com.plant.eam.app.sync.SyncWorkSchedule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Duration

@DisplayName("AC-NTF-006 通知和用户触发立即安排持久化同步")
class AC_NTF_006_SyncWorkScheduleTest {
    @Test
    fun `立即触发不等待后台同步间隔`() {
        val queue = RecordingQueue()

        SyncWorkSchedule(queue).triggerImmediately()

        assertEquals(1, queue.immediateCount)
        assertEquals(emptyList<Duration>(), queue.delays)
    }

    @Test
    fun `成功同步后按五分钟计划间隔联网续排`() {
        val queue = RecordingQueue()

        SyncWorkSchedule(queue).afterSuccessfulRun()

        assertEquals(listOf(Duration.ofMinutes(5)), queue.delays)
    }

    private class RecordingQueue : PersistentSyncTaskQueue {
        var immediateCount = 0
        val delays = mutableListOf<Duration>()

        override fun enqueueImmediate() {
            immediateCount += 1
        }

        override fun enqueueAfter(delay: Duration) {
            delays += delay
        }
    }
}
