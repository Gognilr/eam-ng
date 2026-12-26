package com.plant.eam.app.sync

import java.security.MessageDigest
import java.util.UUID

data class UploadChunk(
    val number: Int,
    val offsetBytes: Long,
    val bytes: ByteArray,
)

interface UploadTransport {
    fun put(
        fileId: UUID,
        chunk: UploadChunk,
    ): Boolean

    /** 成功返回表示服务端已完成其 expectedSha256 校验；错误必须抛出，不能伪造摘要。 */
    fun complete(
        fileId: UUID,
        sha256: String,
    )
}

interface UploadContentSource {
    val sizeBytes: Long

    fun read(
        offsetBytes: Long,
        maximumBytes: Int,
    ): ByteArray

    fun sha256(): String
}

interface FileUploadProgressStore {
    fun nextOffset(fileId: UUID): Long

    fun recordAcknowledged(
        fileId: UUID,
        nextOffset: Long,
    )
}

class InMemoryFileUploadProgressStore : FileUploadProgressStore {
    private val offsets = mutableMapOf<UUID, Long>()

    @Synchronized
    override fun nextOffset(fileId: UUID): Long = offsets[fileId] ?: 0L

    @Synchronized
    override fun recordAcknowledged(
        fileId: UUID,
        nextOffset: Long,
    ) {
        require(nextOffset >= (offsets[fileId] ?: 0L)) { "分片进度不能回退" }
        offsets[fileId] = nextOffset
    }
}

class ResumableFileUploader(
    private val transport: UploadTransport,
    private val progress: FileUploadProgressStore,
    private val chunkSize: Int = CHUNK_SIZE,
) {
    init {
        require(chunkSize == CHUNK_SIZE) { "分片大小必須为 1 MiB" }
    }

    fun upload(
        fileId: UUID,
        content: ByteArray,
    ): String {
        val source =
            object : UploadContentSource {
                override val sizeBytes: Long = content.size.toLong()

                override fun read(
                    offsetBytes: Long,
                    maximumBytes: Int,
                ): ByteArray {
                    require(offsetBytes in 0..content.size.toLong() && maximumBytes > 0)
                    return content.copyOfRange(offsetBytes.toInt(), minOf(content.size, offsetBytes.toInt() + maximumBytes))
                }

                override fun sha256(): String = content.sha256()
            }
        return upload(fileId, source)
    }

    fun upload(
        fileId: UUID,
        content: UploadContentSource,
    ): String {
        require(content.sizeBytes >= 0) { "文件大小无效" }
        val expectedSha256 = content.sha256()
        require(expectedSha256.matches(Regex("[0-9a-fA-F]{64}"))) { "文件 SHA-256 格式无效" }
        val offsetStart = progress.nextOffset(fileId)
        require(offsetStart in 0L..content.sizeBytes) { "本地分片游标超出文件范围" }
        require(offsetStart == content.sizeBytes || offsetStart % chunkSize == 0L) { "本地分片游标不在分片边界" }
        var offset = offsetStart
        while (offset < content.sizeBytes) {
            val expectedBytes = minOf(chunkSize.toLong(), content.sizeBytes - offset).toInt()
            val bytes = content.read(offset, expectedBytes)
            require(bytes.size == expectedBytes) { "本地文件分片读取长度不匹配" }
            val chunk = UploadChunk((offset / chunkSize).toInt(), offset, bytes)
            check(transport.put(fileId, chunk)) { "服务端未确认文件分片" }
            offset += bytes.size
            progress.recordAcknowledged(fileId, offset)
        }
        check(content.sha256().equals(expectedSha256, ignoreCase = true)) { "上传期间本地文件内容发生变化" }
        transport.complete(fileId, expectedSha256)
        return expectedSha256.lowercase()
    }

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

    private companion object {
        const val CHUNK_SIZE = 1024 * 1024
    }
}
