@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.FileUploadQueuePort
import com.plant.eam.app.sync.FileUploadQueueProcessor
import com.plant.eam.app.sync.FileUploadTask
import com.plant.eam.app.sync.PendingFileUploader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

@DisplayName("AC-FILE-003 文件上传并通过摘要校验后才标记已完成")
class AC_FILE_003_FileUploadQueueProcessorTest {
    @Test
    fun `文件上传并通过摘要校验后才标记已完成`() {
        val task = FileUploadTask(UUID.randomUUID(), "private/photo.jpg", "PHOTO", "a".repeat(64))
        val events = mutableListOf<String>()
        val processor =
            FileUploadQueueProcessor(
                object : FileUploadQueuePort {
                    override fun pending() = listOf(task)

                    override fun markUploaded(
                        fileId: UUID,
                        at: Instant,
                    ) {
                        events += "marked:$fileId"
                    }
                },
                object : PendingFileUploader {
                    override fun upload(task: FileUploadTask): String {
                        events += "uploaded:${task.fileId}"
                        return task.sha256
                    }
                },
                ClockForQueue,
            )

        assertEquals(1, processor.processPending())
        assertEquals(listOf("uploaded:${task.fileId}", "marked:${task.fileId}"), events)
    }

    @Test
    fun `摘要不一致或上传失败时保留文件队列状态`() {
        val task = FileUploadTask(UUID.randomUUID(), "private/photo.jpg", "PHOTO", "a".repeat(64))
        var marked = false
        val queue =
            object : FileUploadQueuePort {
                override fun pending() = listOf(task)

                override fun markUploaded(
                    fileId: UUID,
                    at: Instant,
                ) {
                    marked = true
                }
            }
        val processor =
            FileUploadQueueProcessor(
                queue,
                object : PendingFileUploader {
                    override fun upload(task: FileUploadTask): String = "b".repeat(64)
                },
                ClockForQueue,
            )

        assertThrows(IllegalStateException::class.java) { processor.processPending() }
        assertEquals(false, marked)
    }

    private object ClockForQueue : java.time.Clock() {
        override fun getZone() = java.time.ZoneOffset.UTC

        override fun withZone(zone: java.time.ZoneId) = this

        override fun instant() = Instant.parse("2026-10-01T12:00:00Z")
    }
}
