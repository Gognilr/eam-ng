package com.plant.eam.contractor.scenario;

import com.plant.eam.contractor.app.MovementScenarioFixture;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_CTR_010_MovementTest extends MovementScenarioFixture {
    @Test
    @DisplayName("AC-CTR-010 实收十件分六、四放行，多扣失败且余量可回读")
    void split() {
        verifySplit();
    }

    @Test
    @DisplayName("AC-CTR-011 本厂财产未审批不能放行，异单行号拒绝")
    void approval() {
        verifyApproval();
    }

    @Test
    @DisplayName("AC-MAINT-013 外修逐台出门，原机返厂，换机不销账")
    void original() {
        verifyOriginal();
    }

    @Test
    @DisplayName("AC-CTR-010 后续写失败回滚前行核减")
    void rollback() {
        verifyRollback();
    }
}
