package com.plant.eam.inspection.scenario;

import com.plant.eam.inspection.app.RiskMaterialScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_HZ_011_RiskMaterialTest extends RiskMaterialScenarioFixture {
    @Test
    @DisplayName("AC-HZ-011 续排仍核设备和原项，重名、跨设备和停用不能替代")
    void matchedSnapshot() {
        verifyMatchedSnapshot();
    }
}
