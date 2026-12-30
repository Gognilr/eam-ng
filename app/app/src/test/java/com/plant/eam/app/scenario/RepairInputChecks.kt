package com.plant.eam.app.scenario

import com.plant.eam.app.feature.inspection.data.RepairInput
import com.plant.eam.app.feature.inspection.data.repairEntry
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant

abstract class RepairInputChecks {
    @Test
    @DisplayName("AC-MAINT-019 现场报修选项与离线边界")
    fun offlineIsCollectionOnly() {
        val time = Instant.parse("2026-12-27T01:00:00Z")
        val raw = RepairInput("TEST-PUMP", "create", "异常声音")
        val local = repairEntry("fixture", raw, false, time, 1)
        assertNull(local.attempt)
        assertFalse(local.pending)
        assertThrows(IllegalArgumentException::class.java) { repairEntry("fixture", raw.copy(action = "take"), false, time, 2) }
        assertThrows(IllegalArgumentException::class.java) {
            repairEntry("fixture", raw.copy(action = "refuse", text = "", version = 1), true, time, 3)
        }
    }
}
