package com.plant.eam.app.sync

import com.plant.eam.app.database.FileUploadDao
import java.time.Instant
import java.util.UUID

class RoomFileUploadQueuePort(
    private val dao: FileUploadDao,
    private val owner: String,
) : FileUploadQueuePort {
    override fun pending(): List<FileUploadTask> =
        dao.pending(owner).map { row ->
            FileUploadTask(UUID.fromString(row.fileId), row.localPath, row.category, row.sha256)
        }

    override fun markUploaded(
        fileId: UUID,
        at: Instant,
    ) {
        check(dao.markUploaded(owner, fileId.toString(), at) == 1) { "文件队列记录不存在，未确认上传" }
    }
}
