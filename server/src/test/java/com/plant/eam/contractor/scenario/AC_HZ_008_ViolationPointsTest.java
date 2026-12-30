package com.plant.eam.contractor.scenario;

import com.plant.eam.contractor.app.ViolationPointsScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_HZ_008_ViolationPointsTest extends ViolationPointsScenarioFixture {
    @Test
    @DisplayName("AC-HZ-008 分值由承包商按命中规则计算，已发布无命中不代用字典")
    void points() {
        verifyPoints();
    }
}
