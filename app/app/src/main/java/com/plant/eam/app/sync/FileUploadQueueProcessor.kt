package com.plant.eam.app.sync

import java.time.Clock
import java.time.Instant
import java.util.UUID

data class FileUploadTask(
    val fileId: UUID,
    val localPath: String,
    val category: String,
    val sha256: String,
)

interface FileUploadQueuePort {
    fun pending(): List<FileUploadTask>

    fun markUploaded(
        fileId: UUID,
        at: Instant,
    )
}

fun interface PendingFileUploader {
    fun upload(task: FileUploadTask): String
}

/** 只在服务端完成上传且再次校验本地摘要后推进持久化文件队列。 */
class FileUploadQueueProcessor(
    private val queue: FileUploadQueuePort,
    private val uploader: PendingFileUploader,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun processPending(): Int {
        var completed = 0
        for (task in queue.pending()) {
            require(task.category.isNotBlank()) { "文件队列缺少服务端分类" }
            require(task.sha256.matches(Regex("[0-9a-f]{64}"))) { "文件队列 SHA-256 格式无效" }
            val uploadedDigest = uploader.upload(task)
            check(uploadedDigest == task.sha256) { "服务端完成摘要与本地文件队列不一致" }
            queue.markUploaded(task.fileId, clock.instant())
            completed += 1
        }
        return completed
    }
}
