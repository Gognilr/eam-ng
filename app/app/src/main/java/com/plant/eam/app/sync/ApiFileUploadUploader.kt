package com.plant.eam.app.sync

import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.network.MobileHttpResponseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** File API 适配器；File 模块负责最终 SHA-256 校验，客户端只确认完成响应对应同一文件。 */
class ApiFileUploadUploader(
    private val api: FileUploadControllerApi,
    progress: FileUploadProgressStore,
    private val privateRoot: File,
) {
    private val progress = progress

    fun upload(
        fileId: UUID,
        file: File,
        category: String,
    ): String {
        require(category.isNotBlank()) { "文件分类不能为空" }
        val content = PrivateFileUploadContentSource(file, privateRoot)
        val digest = content.sha256()
        val session =
            runBlocking(Dispatchers.IO) {
                api
                    .initialize1(
                        FileUploadInitRequest(
                            fileId = fileId,
                            category = category,
                            originalName = file.name,
                            totalSize = content.sizeBytes,
                            expectedSha256 = digest,
                            deviceId = null,
                        ),
                    ).requireBody("初始化文件上传")
            }
        require(session.fileId == fileId) { "文件上传会话编号与请求不一致" }
        require(session.chunkSize == CHUNK_BYTES) { "服务端分片大小与移动端协议不一致" }
        val localOffset = progress.nextOffset(fileId)
        val received = requireNotNull(session.received) { "文件上传会话缺少已收分片集合" }.toSet()
        require(received.all { it >= 0 }) { "文件上传会话含有无效分片编号" }
        var contiguousChunks = 0
        while (contiguousChunks in received) contiguousChunks += 1
        require(localOffset <= contiguousChunks.toLong() * CHUNK_BYTES) { "本地文件进度超过服务端确认的连续分片" }

        val transport =
            object : UploadTransport {
                override fun put(
                    fileId: UUID,
                    chunk: UploadChunk,
                ): Boolean {
                    val response = runBlocking(Dispatchers.IO) { api.putChunk(fileId, chunk.number, chunk.bytes) }
                    if (!response.isSuccessful) {
                        throw MobileHttpResponseException.fromResponse(response.code(), "文件分片上传", response.errorBody())
                    }
                    return true
                }

                override fun complete(
                    fileId: UUID,
                    sha256: String,
                ) {
                    val response = runBlocking(Dispatchers.IO) { api.complete1(fileId) }
                    val completed = response.requireBody("完成文件上传")
                    require(completed.id == fileId) { "服务端完成的文件编号与请求不一致" }
                }
            }
        return ResumableFileUploader(transport, progress).upload(fileId, content)
    }

    private fun <T> retrofit2.Response<T>.requireBody(action: String): T {
        if (!isSuccessful) {
            throw MobileHttpResponseException.fromResponse(code(), action, errorBody())
        }
        return body() ?: throw IOException("${action}响应为空")
    }

    private companion object {
        const val CHUNK_BYTES = 1024 * 1024
    }
}

private class PrivateFileUploadContentSource(
    file: File,
    privateRoot: File,
) : UploadContentSource {
    private val file = file.canonicalFile
    private val allowedRoot = privateRoot.canonicalFile.toPath()

    init {
        val path = this.file.toPath()
        require(path.startsWith(allowedRoot) && path != allowedRoot) { "待上传文件必须位于 App 私有目录" }
        require(!Files.isSymbolicLink(file.toPath()) && file.isFile) { "待上传文件不存在或不是普通文件" }
    }

    override val sizeBytes: Long = file.length()

    override fun read(
        offsetBytes: Long,
        maximumBytes: Int,
    ): ByteArray {
        require(offsetBytes >= 0 && maximumBytes > 0 && offsetBytes < sizeBytes) { "文件分片读取位置无效" }
        val expected = minOf(maximumBytes.toLong(), sizeBytes - offsetBytes).toInt()
        return RandomAccessFile(file, "r").use { input ->
            input.seek(offsetBytes)
            ByteArray(expected).also(input::readFully)
        }
    }

    override fun sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
