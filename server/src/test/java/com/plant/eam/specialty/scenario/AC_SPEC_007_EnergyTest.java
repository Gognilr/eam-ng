package com.plant.eam.specialty.scenario;

import static com.plant.eam.specialty.domain.EnergySequence.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.*;

class AC_SPEC_007_EnergyTest {
    @Test
    @DisplayName("AC-SPEC-007 停电与送电各自申请、审批、执行和回执，解除未核实不送电")
    void twoRounds() {
        var chain = steps("POWER", List.of(), List.of());
        assertEquals(
                List.of(
                        "request",
                        "impact",
                        "approve",
                        "disconnect",
                        "test",
                        "tag",
                        "confirm",
                        "verify",
                        "restore-request",
                        "restore-impact",
                        "restore-approve",
                        "energize",
                        "receipt"),
                chain);
        assertFalse(restorable(true, true, false));
        assertFalse(restorable(false, true, true));
        assertTrue(restorable(true, true, true));
    }

    @Test
    @DisplayName("AC-SPEC-008 联锁按专业流程签批，摘除与复位分列")
    void bypass() {
        assertEquals(
                List.of(
                        "request",
                        "process",
                        "executive",
                        "bypass",
                        "restore-request",
                        "restore-approve",
                        "restore",
                        "receipt"),
                steps("INTERLOCK", List.of("process", "executive"), List.of()));
        assertThrows(RuntimeException.class, () -> steps("INTERLOCK", List.of(), List.of()));
    }
}
