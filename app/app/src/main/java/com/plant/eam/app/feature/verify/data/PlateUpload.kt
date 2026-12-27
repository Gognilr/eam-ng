package com.plant.eam.app.feature.verify.data

import com.plant.eam.app.generated.api.FileUploadControllerApi
import com.plant.eam.app.generated.model.FileUploadInitRequest
import com.plant.eam.app.network.MobileHttpResponseException
import com.plant.eam.app.sync.FileUploadProgressStore
import com.plant.eam.app.sync.ResumableFileUploader
import com.plant.eam.app.sync.UploadChunk
import com.plant.eam.app.sync.UploadTransport
import kotlinx.coroutines.runBlocking
import retrofit2.Response
import java.util.UUID

internal fun <T> Response<T>.verifiedBody(): T {
    if (!isSuccessful) throw MobileHttpResponseException.fromResponse(code(), "现场核对", errorBody())
    return checkNotNull(body())
}

// 使用原分片器处理内存原件。服务端分片集合可含空洞，逐片确认并在 complete 请求前落盘。
internal class PlateUpload(
    private val store: VerificationStore,
    private val api: FileUploadControllerApi,
    private val current: () -> Boolean,
) {
    fun upload(input: VerificationRecord): VerificationRecord {
        var record = input
        val attempt = checkNotNull(record.attempt)
        val photo = record.photos[attempt.photoIndex]
        FieldPhotoUpload(api, current).upload(attempt, photo, store.photo(photo), record.photos.size, "plate.jpg") {
            record = store.checkpoint(record, it)
        }
        return record
    }
}

// 核对与巡检共用分片进度算法。业务仓各自校验原号和原状态，不共用待传队列。
internal class FieldPhotoUpload(
    private val api: FileUploadControllerApi,
    private val current: () -> Boolean,
) {
    private fun guard() = check(current())

    fun upload(
        initial: VerificationAttempt,
        photo: PlateMeta,
        bytes: ByteArray,
        count: Int,
        filename: String,
        checkpoint: (VerificationAttempt) -> Unit,
    ) {
        var op = initial
        val id = UUID.fromString(photo.fileId)

        fun save(next: VerificationAttempt) {
            checkpoint(next)
            op = next
        }

        if (op.step == VerificationStep.PARTS) {
            val init = FileUploadInitRequest(id, "PHOTO", filename, bytes.size.toLong(), photo.sha256)
            guard()
            val session = runBlocking { api.initialize1(init) }.verifiedBody()
            guard()
            check(session.fileId == id && session.chunkSize == CHUNK)
            val received = checkNotNull(session.received).toSet()
            check(received.all { it in 0..bytes.lastIndex / CHUNK } && received.containsAll(op.received))
            save(op.copy(received = received))
        } else {
            check(op.step == VerificationStep.COMPLETE)
            check((0..bytes.lastIndex / CHUNK).all { it in op.received })
        }
        val transport =
            object : UploadTransport {
                override fun put(
                    fileId: UUID,
                    chunk: UploadChunk,
                ): Boolean {
                    guard()
                    if (chunk.number in op.received) return true
                    val response = runBlocking { api.putChunk(fileId, chunk.number, chunk.bytes) }
                    if (!response.isSuccessful) {
                        throw MobileHttpResponseException.fromResponse(response.code(), "现场照片分片", response.errorBody())
                    }
                    guard()
                    return true
                }

                override fun complete(
                    fileId: UUID,
                    sha256: String,
                ) {
                    check(sha256 == photo.sha256 && fileId == id)
                    if (op.step != VerificationStep.COMPLETE) save(op.copy(step = VerificationStep.COMPLETE))
                    guard()
                    val file = runBlocking { api.complete1(fileId) }.verifiedBody()
                    guard()
                    check(file.id == id && file.category == "PHOTO" && file.mimeType == "image/jpeg")
                }
            }
        val progress =
            object : FileUploadProgressStore {
                override fun nextOffset(fileId: UUID): Long = if (op.step == VerificationStep.COMPLETE) bytes.size.toLong() else 0L

                override fun recordAcknowledged(
                    fileId: UUID,
                    nextOffset: Long,
                ) {
                    val number = ((nextOffset - 1) / CHUNK).toInt()
                    if (number !in op.received) save(op.copy(received = op.received + number))
                }
            }
        ResumableFileUploader(transport, progress).upload(id, bytes)
        val index = op.photoIndex + 1
        val next = if (index == count) VerificationStep.PUSH else VerificationStep.PARTS
        save(op.copy(step = next, photoIndex = index, received = emptySet()))
    }

    private companion object {
        const val CHUNK = 1024 * 1024 // P3 §3.6
    }
}
