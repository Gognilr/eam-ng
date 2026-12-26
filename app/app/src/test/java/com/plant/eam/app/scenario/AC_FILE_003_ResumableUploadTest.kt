@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.sync.InMemoryFileUploadProgressStore
import com.plant.eam.app.sync.ResumableFileUploader
import com.plant.eam.app.sync.UploadChunk
import com.plant.eam.app.sync.UploadContentSource
import com.plant.eam.app.sync.UploadTransport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.util.UUID

@DisplayName("AC-FILE-003 文件按 1 MiB 分块并在弱网中断后续传校验摘要")
class AC_FILE_003_ResumableUploadTest {
    @Test
    fun `分块只在服务端确认后推进并续传得到一致摘要`() {
        val bytes = ByteArray(2 * 1024 * 1024 + 17) { (it % 251).toByte() }
        val fileId = UUID.fromString("0199a7a0-0000-7000-8000-000000000003")
        val state = InMemoryFileUploadProgressStore()
        val attempts = mutableListOf<UploadChunk>()
        var failOnce = true
        val received = java.io.ByteArrayOutputStream()
        val transport =
            object : UploadTransport {
                override fun put(
                    fileId: UUID,
                    chunk: UploadChunk,
                ): Boolean {
                    attempts += chunk
                    if (chunk.offsetBytes == 1024L * 1024 && failOnce) {
                        failOnce = false
                        throw IllegalStateException("模拟弱网中断")
                    }
                    received.write(chunk.bytes)
                    return true
                }

                override fun complete(
                    fileId: UUID,
                    sha256: String,
                ) {
                    assertEquals(sha256, MessageDigest.getInstance("SHA-256").digest(received.toByteArray()).toHexString())
                }
            }
        val uploader = ResumableFileUploader(transport, state)

        assertThrows(IllegalStateException::class.java) { uploader.upload(fileId, bytes) }
        assertEquals(1024L * 1024, state.nextOffset(fileId))
        assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(), uploader.upload(fileId, bytes))
        assertEquals(1_048_576, attempts.first().bytes.size)
        assertEquals(17, attempts.last().bytes.size)
        assertEquals(2L * 1024 * 1024, attempts.last().offsetBytes)
    }

    @Test
    fun `流式本地内容严格按偏移读取且不需要整体载入内存`() {
        val bytes = ByteArray(1024 * 1024 + 9) { (it % 239).toByte() }
        val fileId = UUID.fromString("0199a7a0-0000-7000-8000-000000000004")
        val state = InMemoryFileUploadProgressStore()
        val received = java.io.ByteArrayOutputStream()
        val transport =
            object : UploadTransport {
                override fun put(
                    fileId: UUID,
                    chunk: UploadChunk,
                ): Boolean {
                    received.write(chunk.bytes)
                    return true
                }

                override fun complete(
                    fileId: UUID,
                    sha256: String,
                ) {
                    assertEquals(sha256, MessageDigest.getInstance("SHA-256").digest(received.toByteArray()).toHexString())
                }
            }
        val source =
            object : UploadContentSource {
                override val sizeBytes = bytes.size.toLong()

                override fun read(
                    offsetBytes: Long,
                    maximumBytes: Int,
                ): ByteArray = bytes.copyOfRange(offsetBytes.toInt(), minOf(bytes.size, offsetBytes.toInt() + maximumBytes))

                override fun sha256(): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
            }

        val digest = ResumableFileUploader(transport, state).upload(fileId, source)

        assertEquals(MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(), digest)
        assertEquals(bytes.toList(), received.toByteArray().toList())
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }
}
