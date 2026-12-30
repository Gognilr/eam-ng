package com.plant.eam.hazard.scenario;

import com.plant.eam.hazard.app.SwitchScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_HZ_012_SwitchTest extends SwitchScenarioFixture {
    @Test
    @DisplayName("AC-HZ-012 开关按当前事实暂停和恢复，迟到事件与积分开关不影响巡检")
    void switches() {
        verifySwitches();
    }
}
