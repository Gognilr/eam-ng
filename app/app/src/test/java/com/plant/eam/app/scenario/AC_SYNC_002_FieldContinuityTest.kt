package com.plant.eam.app.scenario

import com.plant.eam.app.feature.inspection.data.acceptFieldPage
import com.plant.eam.app.feature.inspection.data.advanceEvidence
import com.plant.eam.app.feature.inspection.data.settleInspection
import com.plant.eam.app.feature.verify.data.VerificationAttempt
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.sync.DownloadedDatasetRow
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class AC_SYNC_002_FieldContinuityTest {
    private val id = UUID.randomUUID().toString()
    private val pending = VerificationAttempt(id, Instant.EPOCH.toString(), 1L, VerificationStep.PUSH)

    @Test
    @DisplayName("AC-SYNC-002 改派撤回后拒绝同轮旧页恢复原任务，同版不允许偷换原件")
    fun withdraw() {
        val row = DownloadedDatasetRow(id, 2L, 4L, "{}")
        assertThrows(IllegalStateException::class.java) { acceptFieldPage(row, row.copy(version = 1L), false) }
        assertThrows(IllegalStateException::class.java) { acceptFieldPage(null, row, true) }
        assertThrows(IllegalStateException::class.java) { acceptFieldPage(row, row.copy(json = "[]"), false) }
        acceptFieldPage(row, row.copy(version = 3L, syncSeq = 7L), false)
    }

    @Test
    @DisplayName("AC-SYNC-003 取消后的原拒绝保持冲突，未知与错号不得成功，迟到回执不能覆盖终态")
    fun replay() {
        val reply = SyncOperationResult(id, OperationResultStatus.DUPLICATE, "SYNC-001", null, "REJECTED")
        val rejected = settleInspection(pending, reply, Instant.EPOCH)
        assertEquals(VerificationStep.REJECTED, rejected.step)
        assertEquals(VerificationStep.REVIEW, settleInspection(pending, reply.copy(originalStatus = null), Instant.EPOCH).step)
        assertEquals(VerificationStep.REVIEW, settleInspection(pending, reply.copy(opId = "other"), Instant.EPOCH).step)
        assertThrows(IllegalStateException::class.java) { advanceEvidence(rejected, pending, 0, null) }
    }

    @Test
    @DisplayName("AC-SYNC-005 原始时间不可改，断片不得跳过合并或伪造回执")
    fun evidence() {
        val parts = pending.copy(step = VerificationStep.PARTS, received = setOf(0, 2))
        assertThrows(IllegalStateException::class.java) { advanceEvidence(parts, pending, 1, null) }
        assertThrows(IllegalStateException::class.java) { advanceEvidence(parts, parts.copy(at = "changed"), 1, null) }
        assertThrows(IllegalStateException::class.java) { advanceEvidence(parts, parts.copy(received = setOf(0)), 1, null) }
        val merged = parts.copy(step = VerificationStep.COMPLETE, received = setOf(0, 1, 2))
        advanceEvidence(parts, merged, 1, null)
        advanceEvidence(merged, pending.copy(photoIndex = 1), 1, null)
    }
}
