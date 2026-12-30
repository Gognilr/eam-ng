package com.plant.eam.contractor.scenario;

import com.plant.eam.contractor.app.GateReplayScenarioFixture;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DemoIntegrationTest
class AC_CTR_016_GateReplayTest extends GateReplayScenarioFixture {
    @Test
    @DisplayName("AC-CTR-016 同一终端重发取原回执，换机和改载荷不得复用")
    void concurrent() throws Exception {
        verifyConcurrent();
    }

    @Test
    @DisplayName("AC-CTR-010 回执审计失败回滚，原号仍可重办")
    void rollback() {
        verifyRollback();
    }

    @Test
    @DisplayName("AC-CTR-011 门卫只读范围不能登记厂有出门申请，撤权后不能回读")
    void separation() {
        verifySeparation();
    }
}
