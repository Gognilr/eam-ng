package com.plant.eam.app.scenario

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.feature.inspection.data.CHECK_IN
import com.plant.eam.app.feature.inspection.data.FieldCapture
import com.plant.eam.app.feature.inspection.data.InspectionStore
import com.plant.eam.app.feature.inspection.data.RouteSheet
import com.plant.eam.app.feature.inspection.data.RouteStop
import com.plant.eam.app.feature.inspection.data.URGENT
import com.plant.eam.app.feature.inspection.data.fieldHandling
import com.plant.eam.app.feature.inspection.data.fieldPayload
import com.plant.eam.app.feature.inspection.data.fieldReport
import com.plant.eam.app.feature.inspection.data.sameTarget
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationRows
import com.plant.eam.app.feature.verify.data.VerificationStep
import com.plant.eam.app.generated.model.AnomalyDetail
import com.plant.eam.app.generated.model.AnomalySummary
import com.plant.eam.app.generated.model.AnomalyTarget
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

abstract class FieldRecoveryChecks {
    private val at = Instant.parse("2026-12-27T00:00:00Z")
    private val clock = Clock.fixed(at, ZoneOffset.UTC)
    private val point = RouteStop(1, UUID.randomUUID().toString(), "模拟点", false, listOf(CHECK_IN), "0A01", emptyList())
    private val sheet =
        RouteSheet(UUID.randomUUID().toString(), 5, 8, "模拟路线", at, at.plusSeconds(60), "IN_PROGRESS", true, listOf(point), emptyList())
    private val rows = mutableMapOf<Pair<String, String>, DatasetRowEntity>()
    private var current = true
    private val storage =
        object : VerificationRows {
            override fun read(code: String) = rows.values.filter { it.datasetCode == code }.sortedBy { it.entityId }

            override fun write(rows: List<DatasetRowEntity>) {
                rows.forEach { this@FieldRecoveryChecks.rows[it.datasetCode to it.entityId] = it }
            }

            override fun <T> transaction(block: () -> T) = block()
        }

    private fun store(owner: String = "person-one|terminal-a") = InspectionStore(storage, owner, clock) { current }

    @Test
    @DisplayName("AC-INSP-006 离线紧急照片和说明只保留本机，恢复后仍无操作号或送达回执")
    fun urgentDraftOnly() {
        val shot = PlateShot.capture(at, ByteArray(64) { 3 })
        store().retain(shot)
        store().collectAnomaly("模拟位号", true, "URGENT", "虚构烟雾", listOf(shot.meta), at)
        val saved = store().anomalyDrafts().single()
        assertEquals("URGENT", saved.level)
        assertEquals("模拟位号", saved.code)
        assertArrayEquals(shot.bytes, store().photo(saved.photos.single()))
        assertTrue(store().entries().isEmpty())
        assertTrue(store("other|device").anomalyDrafts().isEmpty())
    }

    @Test
    @DisplayName("AC-INSP-006 在线仅位置紧急上报保留原号和水印照片摘要，不借用打卡凭据")
    fun onlineUrgentTargetAndEvidence() {
        val location = UUID.randomUUID()
        val target = AnomalyTarget(locationId = location, code = "TEST-LOC")
        val shot = PlateShot.capture(at, ByteArray(64) { 7 })
        store().retain(shot)
        val input = fieldReport(target, "URGENT", null, null, null, "模拟紧急现象", listOf(shot.meta))
        assertEquals(location, input.entity)
        assertEquals(URGENT, input.operation)
        assertFalse(input.payload.keys.any { it in setOf("foundAt", "taskPointId", "nfcUid", "equipmentId") })
        val ref =
            input.payload
                .getValue("photos")
                .jsonArray
                .single()
                .jsonObject
        assertEquals(shot.meta.fileId, ref.getValue("fileId").jsonPrimitive.content)
        assertEquals(shot.meta.sha256, ref.getValue("sha256").jsonPrimitive.content)
        val frozen =
            store().freeze(
                input.entity.toString(),
                input.version,
                input.operation,
                0,
                input.payload,
                input.photos,
                emptyMap(),
                at,
                input.code,
            )
        assertEquals(frozen, store().entries().single())
        assertTrue(frozen.sameTarget(target))
        assertFalse(frozen.sameTarget(target.copy(locationId = UUID.randomUUID())))
        assertThrows(IllegalStateException::class.java) {
            fieldReport(target, "WARN", null, null, null, "位置不能代替设备", emptyList())
        }
    }

    @Test
    @DisplayName("AC-INSP-011 现场处置按服务器动作和原版本，空说明、无照片和越权动作均不能冻结")
    fun onsiteEvidence() {
        val detail =
            AnomalyDetail(
                anomaly = AnomalySummary(id = UUID.randomUUID(), version = 8),
                availableActions = listOf("onsite-fixed"),
            )
        val photos = listOf(PlateShot.capture(at, ByteArray(64) { 8 }).meta)
        val entry = fieldHandling(detail, "onsite-fixed", "模拟处理完成", null, photos)
        assertEquals(8, entry.version)
        assertThrows(IllegalStateException::class.java) { fieldHandling(detail, "onsite-fixed", " ", null, photos) }
        assertThrows(IllegalStateException::class.java) { fieldHandling(detail, "onsite-fixed", "已处理", null, emptyList()) }
        assertThrows(IllegalStateException::class.java) { fieldHandling(detail, "recheck-ok", "已处理", null, photos) }
    }

    @Test
    fun localCollectionIsNeverAnOperation() {
        val shot = PlateShot.capture(at, ByteArray(350_000) { 2 })
        store().retain(shot)
        val draft = FieldCapture(reason = "标签丢失", evidence = listOf(shot.meta), scannedAt = at.toString())
        assertFalse(point.canCollect(true, FieldCapture(reason = "标签丢失")))
        assertTrue(point.canCollect(true, draft))
        store().collect(sheet, point, draft, at)
        val restored = store().local().single()
        assertEquals(draft, restored.input)
        assertTrue(restored.matches(sheet, point))
        assertFalse(restored.matches(sheet.copy(version = 9), point))
        assertFalse(restored.matches(sheet, point.copy(point = UUID.randomUUID().toString())))
        assertArrayEquals(shot.bytes, store().photo(shot.meta))
        assertTrue(store().entries().isEmpty())
        assertTrue(store("person-two|terminal-a").local().isEmpty())
        assertTrue(store("person-one|terminal-b").local().isEmpty())
        current = false
        assertThrows(IllegalStateException::class.java) { store().local() }
    }

    @Test
    fun keepOriginalNumberBodyAndTerminalResult() {
        val input = FieldCapture(tag = point.tag, scannedAt = at.toString())
        val body = fieldPayload(sheet, CHECK_IN, 1, input, at)

        fun freeze() = store().freeze(sheet.id, sheet.version, CHECK_IN, 1, body, emptyList(), emptyMap(), at)
        val ready = freeze()
        assertThrows(IllegalStateException::class.java) { ready.operation() }
        val initial = store().dispatch(ready)
        assertThrows(IllegalStateException::class.java) { freeze() }
        assertEquals(initial.operation(), store().entries().single().operation())
        assertTrue(store("person-two|terminal-a").entries().isEmpty())
        val op = initial.attempt
        val pending = store().advance(initial, op.copy(step = VerificationStep.REVIEW))
        assertThrows(IllegalStateException::class.java) { store().advance(initial, op.copy(step = VerificationStep.APPLIED)) }
        val again = store().advance(pending, op)
        assertEquals(initial.operation(), again.operation())
        store().advance(again, op.copy(step = VerificationStep.REJECTED))
        assertThrows(IllegalStateException::class.java) { store().advance(again, op.copy(step = VerificationStep.APPLIED)) }
        assertEquals(
            VerificationStep.REJECTED,
            store()
                .entries()
                .single()
                .attempt.step,
        )
    }
}
