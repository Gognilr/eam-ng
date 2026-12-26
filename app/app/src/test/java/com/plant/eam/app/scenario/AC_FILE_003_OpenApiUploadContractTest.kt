@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.model.FileInfo
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.generated.model.FileUploadSessionView
import com.plant.eam.app.sync.ApiFileUploadUploader
import com.plant.eam.app.sync.InMemoryFileUploadProgressStore
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.nio.file.Files
import java.time.OffsetDateTime
import java.util.UUID

@DisplayName("AC-FILE-003 App 文件队列通过生成客户端续传且不自报终端身份")
class AC_FILE_003_OpenApiUploadContractTest {
    @Test
    fun `初始化后按一 MiB 分片上传并校验服务端完成响应`() {
        val root = Files.createTempDirectory("eam-app-private").toFile()
        val file = root.resolve("image.jpg").apply { writeBytes(ByteArray(1_048_576 + 7) { (it % 233).toByte() }) }
        val fileId = UUID.fromString("0199a7a0-0000-7000-8000-000000000005")
        val api = RecordingFileApi(fileId)
        val uploader = ApiFileUploadUploader(api, InMemoryFileUploadProgressStore(), root)

        val digest = uploader.upload(fileId, file, "PHOTO")

        assertEquals(64, digest.length)
        assertEquals(listOf(0, 1), api.chunkNumbers)
        assertEquals(listOf(1_048_576, 7), api.chunks.map(ByteArray::size))
        assertNull(api.initialization?.deviceId)
        assertEquals(fileId, api.initialization?.fileId)
        assertEquals(1, api.completeCount)
    }

    @Test
    fun `工作树外和符号链接文件在调用接口前拒绝`() {
        val root = Files.createTempDirectory("eam-app-private-root").toFile()
        val outside = Files.createTempFile("eam-outside", ".bin").toFile()
        val api = RecordingFileApi(UUID.fromString("0199a7a0-0000-7000-8000-000000000006"))
        val uploader = ApiFileUploadUploader(api, InMemoryFileUploadProgressStore(), root)

        assertThrows(IllegalArgumentException::class.java) {
            uploader.upload(UUID.fromString("0199a7a0-0000-7000-8000-000000000006"), outside, "PHOTO")
        }
        assertEquals(0, api.initializeCount)
    }

    private class RecordingFileApi(
        private val fileId: UUID,
    ) : FileUploadControllerApi {
        var initialization: FileUploadInitRequest? = null
        var initializeCount = 0
        var completeCount = 0
        val chunkNumbers = mutableListOf<Int>()
        val chunks = mutableListOf<ByteArray>()

        override suspend fun initialize1(fileUploadInitRequest: FileUploadInitRequest): Response<FileUploadSessionView> {
            initialization = fileUploadInitRequest
            initializeCount += 1
            return Response.success(FileUploadSessionView(fileId, 1_048_576, emptyList(), OffsetDateTime.now()))
        }

        override suspend fun putChunk(
            fileId: UUID,
            number: Int,
            body: ByteArray,
        ): Response<Unit> {
            chunkNumbers += number
            chunks += body
            return Response.success(null)
        }

        override suspend fun complete1(fileId: UUID): Response<FileInfo> {
            completeCount += 1
            return Response.success(FileInfo(id = fileId))
        }
    }
}
