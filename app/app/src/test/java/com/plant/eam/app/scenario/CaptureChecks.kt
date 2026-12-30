package com.plant.eam.app.scenario

import com.plant.eam.app.database.DatasetRowEntity
import com.plant.eam.app.feature.inspection.data.FieldInput
import com.plant.eam.app.feature.inspection.data.HAZARD_REPORT
import com.plant.eam.app.feature.inspection.data.InspectionStore
import com.plant.eam.app.feature.verify.data.PlateShot
import com.plant.eam.app.feature.verify.data.VerificationRows
import com.plant.eam.app.feature.verify.data.VerificationStep
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

abstract class CaptureChecks {
    @Test
    @DisplayName("AC-HZ-001 采集稿无离线授权，原件受本人本机保护，联网重试只用原号")
    fun recoverByOriginalAttempt() {
        val data = mutableMapOf<Pair<String, String>, DatasetRowEntity>()
        val rows =
            object : VerificationRows {
                override fun read(code: String) = data.values.filter { it.datasetCode == code }.sortedBy { it.entityId }

                override fun write(rows: List<DatasetRowEntity>) {
                    rows.forEach { data[it.datasetCode to it.entityId] = it }
                }

                override fun <T> transaction(block: () -> T) = block()
            }
        val clock = Clock.fixed(Instant.parse("2026-12-27T00:00:00Z"), ZoneOffset.UTC)
        var valid = true
        val store = InspectionStore(rows, "a|one", clock) { valid }
        val image = PlateShot.capture(clock.instant(), byteArrayOf(1, 2, 3))
        val report = """{"code":"P-01","location":false,"foundAt":"2026-12-27T00:00:00Z","photos":[]}"""
        val input = FieldInput("hazard", "P-01", report, HAZARD_REPORT, listOf(image.meta))
        assertThrows(IllegalStateException::class.java) { store.startField(input, false) }
        store.retain(image)
        val draft = store.startField(input, false)
        assertNull(draft.attempt)
        assertTrue(InspectionStore(rows, "b|one", clock) { true }.fieldEntries().isEmpty())
        assertTrue(InspectionStore(rows, "a|two", clock) { true }.fieldEntries().isEmpty())
        val online = input.copy(draftKey = draft.key)
        assertThrows(IllegalStateException::class.java) {
            store.startField(online.copy(body = report.replace("P-01", "P-02")), true)
        }
        val entry = store.startField(online, true)
        assertEquals(entry.key, entry.attempt?.opId)
        assertEquals(VerificationStep.PARTS, entry.attempt?.step)
        assertThrows(IllegalStateException::class.java) { store.startField(online, true) }
        val resumed = InspectionStore(rows, "a|one", clock) { valid }.fieldEntries().single { it.pending }
        assertEquals(entry, resumed)
        valid = false
        assertThrows(IllegalStateException::class.java) { store.fieldEntries() }
    }
}
