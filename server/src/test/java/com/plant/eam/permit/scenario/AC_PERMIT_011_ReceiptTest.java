package com.plant.eam.permit.scenario;

import com.plant.eam.permit.app.ReceiptScenarioFixture;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DemoIntegrationTest
class AC_PERMIT_011_ReceiptTest extends ReceiptScenarioFixture {
    @Test
    @DisplayName("AC-PERMIT-011 同人同机并发重传只记一次，换机和改内容拒绝")
    void replay() throws Exception {
        verifyReplay();
    }

    @Test
    @DisplayName("AC-PERMIT-010 审计失败时回执与票状态同事务回滚")
    void rollback() {
        verifyRollback();
    }

    @Test
    @DisplayName("AC-PERMIT-017 撤权后不能按已知标识回读历史")
    void hidden() {
        verifyHidden();
    }
}
