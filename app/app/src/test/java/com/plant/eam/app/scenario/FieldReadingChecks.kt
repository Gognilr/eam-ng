package com.plant.eam.app.scenario

import com.plant.eam.app.feature.inspection.data.FieldAnswer
import com.plant.eam.app.feature.inspection.data.FieldCapture
import com.plant.eam.app.feature.inspection.data.FieldEquipment
import com.plant.eam.app.feature.inspection.data.FieldItem
import com.plant.eam.app.feature.inspection.data.FieldPoint
import com.plant.eam.app.feature.inspection.data.FieldRow
import com.plant.eam.app.feature.inspection.data.RouteSheet
import com.plant.eam.app.feature.inspection.data.RouteStop
import com.plant.eam.app.feature.inspection.data.SUBMIT
import com.plant.eam.app.feature.inspection.data.fieldPayload
import com.plant.eam.app.feature.inspection.data.markNormal
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

abstract class FieldReadingChecks {
    private val vibration =
        FieldItem(
            id = "sample",
            version = 2,
            name = "轴承振动",
            type = "MEASURE",
            states = listOf("RUNNING"),
            points = listOf(FieldPoint("H", "水平"), FieldPoint("V", "垂直")),
            warnHigh = "5",
            alarmHigh = "8",
            photoRule = "ON_ABNORMAL",
        )

    @Test
    @DisplayName("AC-INSP-003 原版状态、测点、限值与逐项确认")
    fun thresholdsAndPrecision() {
        assertFalse(vibration.applies("UNDER_REPAIR"))
        assertFalse(vibration.applies("STANDBY"))
        assertTrue(vibration.applies("RUNNING"))
        assertEquals("NORMAL", vibration.level(FieldAnswer("5")))
        assertEquals("WARN", vibration.level(FieldAnswer("8")))
        assertEquals("ALARM", vibration.level(FieldAnswer("8.000001")))
        assertTrue(vibration.needsPhoto(FieldAnswer("8.1")))
        assertNull(vibration.level(FieldAnswer("8.0000001")))
        assertNull(vibration.level(FieldAnswer("1e5")))
        assertNull(vibration.level(FieldAnswer("1000000000000")))
    }

    @Test
    fun wholeStopAndExplicitStart() {
        val id = UUID.randomUUID().toString()
        val at = Instant.parse("2026-12-27T01:00:00Z")
        val rows = vibration.points.map { FieldRow(id, vibration, it, null) }
        val machine = FieldEquipment(id, 5, "模拟泵", "STANDBY", rows)
        val stop = RouteStop(1, null, "模拟对象", false, listOf(SUBMIT), null, listOf(machine))
        val sheet =
            RouteSheet(UUID.randomUUID().toString(), 1, 2, "模拟任务", at, at.plusSeconds(60), "IN_PROGRESS", false, listOf(stop), emptyList())
        val one = FieldCapture(states = mapOf(id to "RUNNING")).record(rows.first(), FieldAnswer("0"))
        assertThrows(IllegalStateException::class.java) { fieldPayload(sheet, SUBMIT, 1, one, at) }
        val high = one.record(rows.last(), FieldAnswer("9"))
        assertThrows(IllegalStateException::class.java) { fieldPayload(sheet, SUBMIT, 1, high, at) }
        val complete = one.record(rows.last(), FieldAnswer("1.125"))
        val body = fieldPayload(sheet, SUBMIT, 1, complete, at)
        assertFalse("taskPointId" in body)
        val result =
            body
                .getValue("machines")
                .jsonArray
                .single()
                .jsonObject
        val run = result.getValue("runEvent").jsonObject
        assertEquals("START", run.getValue("type").jsonPrimitive.content)
        assertEquals("true", run.getValue("confirmed").toString())
        assertEquals("5", run.getValue("version").toString())
        val readings = result.getValue("readings").jsonArray.map { it.jsonObject }
        assertEquals(listOf("H", "V"), readings.map { it.getValue("pointCode").jsonPrimitive.content })
        assertEquals(listOf("0", "1.125"), readings.map { it.getValue("valueNum").toString() })
        assertEquals(2, readings.map { it.getValue("id") }.distinct().size)
    }

    @Test
    fun neverOverwriteOrInferAnObservation() {
        val observe = vibration.copy(type = "OBSERVE")
        val count = vibration.copy(type = "COUNT", countLevel = "WARN")
        val abnormal = FieldAnswer("ABNORMAL", "LEAK")
        assertEquals(abnormal, markNormal(observe, abnormal))
        assertEquals(FieldAnswer("NORMAL"), markNormal(observe, FieldAnswer()))
        assertEquals(FieldAnswer(), markNormal(vibration, FieldAnswer()))
        assertEquals(FieldAnswer(), markNormal(count, FieldAnswer()))
        assertNull(count.level(FieldAnswer()))
        assertNull(count.level(FieldAnswer("-1")))
        assertEquals("NORMAL", count.level(FieldAnswer("0")))
        assertEquals("WARN", count.level(FieldAnswer("1")))
    }
}
