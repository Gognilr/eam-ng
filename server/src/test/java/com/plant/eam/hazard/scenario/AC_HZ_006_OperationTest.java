package com.plant.eam.hazard.scenario;

import com.plant.eam.hazard.app.OperationScenarioFixture;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DemoIntegrationTest
class AC_HZ_006_OperationTest extends OperationScenarioFixture {
    @Test
    @DisplayName("AC-HZ-006 同号并发只有一个原件，换人或改报文不能取回执")
    void concurrentReceipt() throws Exception {
        verifyConcurrentReceipt();
    }

    @Test
    @DisplayName("AC-HZ-006 审计未落账则原件、操作号一并回滚，修复后按原号重试")
    void rollback() {
        verifyRollback();
    }
}
