package com.plant.eam.app.scenario

import com.plant.eam.app.feature.inspection.data.RepairInput
import com.plant.eam.app.feature.inspection.data.repairEntry
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

abstract class ExecutionInputChecks {
    @Test
    @DisplayName("AC-MAINT-018 本机采集不进入提交队列，开工与恢复必须联网")
    fun onlyLocalNotesWhenDisconnected() {
        val time = Instant.parse("2026-01-01T00:00:00Z")
        val input = RepairInput(UUID.randomUUID().toString(), "collect-work", "更换密封")
        val saved = repairEntry("fixture", input, false, time, 1)
        assertNull(saved.attempt)
        assertFalse(saved.pending)
        for (action in listOf("start", "resume", "complete", "sign-accept")) {
            assertThrows(IllegalArgumentException::class.java) {
                repairEntry("fixture", input.copy(action = action, version = 1, execution = "{}"), false, time, 2)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { repairEntry("fixture", input, true, time, 3) }
    }
}
