package com.plant.eam.app.scenario

import com.plant.eam.app.feature.inspection.data.CHECK_IN
import com.plant.eam.app.feature.inspection.data.DAMAGE
import com.plant.eam.app.feature.inspection.data.FieldCapture
import com.plant.eam.app.feature.inspection.data.InspectionAccess
import com.plant.eam.app.feature.inspection.data.RouteSheet
import com.plant.eam.app.feature.inspection.data.RouteStop
import com.plant.eam.app.feature.inspection.data.SUBMIT
import com.plant.eam.app.feature.inspection.data.fieldPayload
import com.plant.eam.app.feature.inspection.data.settleInspection
import com.plant.eam.app.feature.verify.data.VerificationAttempt
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.security.TerminalMode
import com.plant.eam.app.sync.OperationResultStatus
import com.plant.eam.app.sync.SyncOperationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

abstract class FieldOperationChecks {
    private val point = UUID.randomUUID().toString()
    private val stop = RouteStop(1, point, "点一", false, listOf(CHECK_IN, DAMAGE), "0A01", emptyList())
    private val task = UUID.randomUUID().toString()
    private val at = Instant.parse("2026-12-27T01:00:00Z")
    private val sheet = RouteSheet(task, 4, 6, "路线", at, at.plusSeconds(60), "IN_PROGRESS", true, listOf(stop), emptyList())

    @Test
    @DisplayName("AC-INSP-002 现场准入、真实标签与原号回执")
    fun deviceAndTag() {
        assertFalse(InspectionAccess.controlled("PHONE", TerminalMode.PERSONAL))
        assertFalse(InspectionAccess.controlled("EX_PAD", TerminalMode.PERSONAL))
        assertTrue(InspectionAccess.controlled("EX_PHONE", TerminalMode.PERSONAL))
        assertTrue(InspectionAccess.controlled("EX_PAD", TerminalMode.SHARED))
        assertThrows(IllegalStateException::class.java) { fieldPayload(sheet, CHECK_IN, 1, FieldCapture(tag = "F001"), at) }
        assertThrows(IllegalStateException::class.java) { fieldPayload(sheet, DAMAGE, 1, FieldCapture(reason = "标签损坏"), at) }
        assertThrows(IllegalStateException::class.java) { fieldPayload(sheet, SUBMIT, 1, FieldCapture(), at) }
        val payload = fieldPayload(sheet, CHECK_IN, 1, FieldCapture(tag = "0A01"), at)
        assertEquals(setOf("planVersion", "seq", "taskPointId", "nfcUid"), payload.keys)
        assertEquals("4", payload.getValue("planVersion").toString())
        assertFalse(stop.toString().contains("0A01"))
    }

    @Test
    fun ambiguousAcknowledgementAndClock() {
        val op = VerificationAttempt(UUID.randomUUID().toString(), at.toString(), 1, VerificationStep.PUSH)
        val duplicate = SyncOperationResult(op.opId, OperationResultStatus.DUPLICATE, null, null)
        assertEquals(VerificationStep.REVIEW, settleInspection(op, duplicate, at).step)
        assertEquals(VerificationStep.REJECTED, settleInspection(op, duplicate.copy(originalStatus = "REJECTED"), at).step)
        val applied = duplicate.copy(originalStatus = "APPLIED")
        assertEquals(VerificationStep.APPLIED, settleInspection(op, applied, at).step)
        assertEquals(VerificationStep.REVIEW, settleInspection(op, applied.copy(opId = task), at).step)
        assertEquals(VerificationStep.REVIEW, settleInspection(op, null, at).step)
        val retry = settleInspection(op, duplicate.copy(status = OperationResultStatus.RETRY), at)
        assertTrue(retry.retryAt > at.toEpochMilli())
        assertEquals(op.opId, retry.opId)
        assertEquals(op.at, retry.at)
    }
}
