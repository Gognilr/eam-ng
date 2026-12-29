@file:Suppress("ktlint:standard:class-naming")

package com.plant.eam.app.scenario

import com.plant.eam.app.feature.specialty.scannedEquipment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("AC-SPEC-001 合规任务扫码核实设备")
class AC_SPEC_001_ComplianceScanTest {
    @Test
    fun onlyEquipment() {
        assertEquals("EQ0123456", scannedEquipment("EAM1:EQ:EQ0123456"))
        assertNull(scannedEquipment("EAM1:LOC:EQ0123456"))
        assertNull(scannedEquipment("EAM1:EQ:EQ0123456:EQ0123456"))
        assertNull(scannedEquipment("EQ0123456"))
    }
}
