@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.generated.api.MobileSyncControllerApi
import com.plant.eam.app.generated.model.OperationResult
import com.plant.eam.app.generated.model.PullResult
import com.plant.eam.app.generated.model.PushResult
import com.plant.eam.app.generated.model.SyncDeviceStatusRequest
import com.plant.eam.app.generated.model.SyncPullRequest
import com.plant.eam.app.generated.model.SyncPushRequest
import com.plant.eam.app.sync.InMemoryOperationQueueStore
import com.plant.eam.app.sync.OperationQueue
import com.plant.eam.app.sync.RetrofitMobileSyncGateway
import com.plant.eam.app.sync.SyncPushClient
import com.plant.eam.app.sync.WorkOrderOperation
import com.plant.eam.app.sync.WorkOrderTarget
import com.plant.eam.app.sync.enqueueWork
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import retrofit2.Response
import java.time.Instant
import java.util.UUID

@DisplayName("AC-MAINT-018 维修补传沿用原实物、服务端版本和动作")
class AC_MAINT_018_WorkOrderOperationsTest {
    private val store = InMemoryOperationQueueStore()
    private val queue = OperationQueue(store)
    private val id = UUID.randomUUID()

    @Test
    fun unsafeCompletionNeverEntersQueue() {
        val data =
            """{"version":8,"record":{"part":"泵","mode":"异响","cause":"磨损","measure":"更换","repairResult":"TEMPORARY","techStatus":"GOOD"}}"""
        assertThrows(IllegalArgumentException::class.java) {
            queue.enqueue("maint.wo.complete", id.toString(), data, emptyList(), Instant.EPOCH, false)
        }
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun absentActionAndIncompleteRecordsDoNotWrite() {
        val target = WorkOrderTarget(id, 7, setOf("log"))
        assertThrows(IllegalArgumentException::class.java) { queue.enqueueWork(WorkOrderOperation.Take(target), Instant.EPOCH) }
        assertThrows(IllegalArgumentException::class.java) { queue.enqueueWork(WorkOrderOperation.Log(target, " "), Instant.EPOCH) }
        val current = target.copy(availableActions = setOf("complete"))
        val incomplete = WorkOrderOperation.Complete(current, "泵", "异响", " ", "更换", "GOOD")
        assertThrows(IllegalArgumentException::class.java) { queue.enqueueWork(incomplete, Instant.EPOCH) }
        assertThrows(IllegalArgumentException::class.java) {
            queue.enqueueWork(incomplete.copy(cause = "磨损", techStatus = "?"), Instant.EPOCH)
        }
        assertTrue(queue.pending().isEmpty())
    }

    @Test
    fun preservesOccurrenceVersionAndOriginalRejection() {
        val request = capture()
        assertEquals(3, request.receiptVersion)
        val ops = request.ops.map { it.jsonObject }
        assertEquals(
            listOf("maint.wo.report", "maint.wo.take", "maint.wo.log", "maint.wo.complete"),
            ops.map { it.getValue("opType").jsonPrimitive.content },
        )
        val data = ops.map { it.getValue("payload").jsonObject }
        assertEquals(
            "2020-01-01T15:59:00Z",
            data
                .first()
                .getValue("occurredAt")
                .jsonPrimitive.content,
        )
        assertEquals(
            "轴端\"异响\"",
            data
                .first()
                .getValue("symptom")
                .jsonPrimitive.content,
        )
        assertEquals(listOf("4", "6", "8"), data.drop(1).map { it.getValue("version").jsonPrimitive.content })
        assertEquals(ops[2]["opId"], data.last()["prerequisiteOpId"])
        assertEquals(
            "FULL",
            data
                .last()
                .getValue("record")
                .jsonObject
                .getValue("repairResult")
                .jsonPrimitive.content,
        )
        val retained =
            requireNotNull(
                store.find(
                    UUID.fromString(
                        ops
                            .last()
                            .getValue("opId")
                            .jsonPrimitive.content,
                    ),
                ),
            )
        assertEquals("REJECTED", retained.status)
        assertEquals(listOf(photo.toString()), retained.fileIds)
        assertTrue(queue.pending().isEmpty())
    }

    private val photo = UUID.randomUUID()

    internal fun capture(): SyncPushRequest {
        val at = Instant.parse("2020-01-01T15:59:00Z")
        val later = at.plusSeconds(120)
        val report = WorkOrderOperation.Report(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), at, "轴端\"异响\"")
        queue.enqueueWork(report, later)
        queue.enqueueWork(WorkOrderOperation.Take(WorkOrderTarget(id, 4, setOf("take"))), later)
        val log = queue.enqueueWork(WorkOrderOperation.Log(WorkOrderTarget(id, 6, setOf("log")), "核对原物"), later)
        val target = WorkOrderTarget(id, 8, setOf("complete"))
        queue.enqueueWork(WorkOrderOperation.Complete(target, "泵体", "异响", "磨损", "更换", "GOOD", photo), later, log.opId)
        val api = CaptureApi()
        val client = SyncPushClient(RetrofitMobileSyncGateway(api), OperationQueue(store)) { it == listOf(photo.toString()) }
        assertEquals(3, client.pushNextBatch())
        return api.request
    }

    private class CaptureApi : MobileSyncControllerApi {
        lateinit var request: SyncPushRequest

        override suspend fun push(syncPushRequest: SyncPushRequest): Response<PushResult> {
            request = syncPushRequest
            val results =
                request.ops.map { op ->
                    val id =
                        op.jsonObject
                            .getValue("opId")
                            .jsonPrimitive.content
                    if (op == request.ops.last()) {
                        OperationResult(id, "DUPLICATE", originalStatus = "REJECTED")
                    } else {
                        OperationResult(id, "APPLIED")
                    }
                }
            return Response.success(PushResult(results))
        }

        override suspend fun pull(syncPullRequest: SyncPullRequest): Response<PullResult> = error("不下拉")

        override suspend fun status(syncDeviceStatusRequest: SyncDeviceStatusRequest): Response<Unit> = error("不上报")
    }
}
