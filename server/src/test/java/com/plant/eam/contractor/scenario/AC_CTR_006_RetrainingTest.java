package com.plant.eam.contractor.scenario;

import com.plant.eam.contractor.app.RetrainingScenarioFixture;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_CTR_006_RetrainingTest extends RetrainingScenarioFixture {
    @Test
    @DisplayName("AC-CTR-006 技术服务复训成绩及重交只归当类当轮，记分暂停不解除")
    void servicePassDoesNotRestoreEntry() {
        verifyServicePassDoesNotRestoreEntry();
    }

    @Test
    @DisplayName("AC-CTR-012 独立暂停不因施工三级齐全或增加其他类型成绩而解除")
    void independentSuspensionIsNotAnExamOutcome() {
        verifyIndependentSuspensionIsNotAnExamOutcome();
    }

    @Test
    @DisplayName("AC-CTR-006 人员暂停允许复训，原卷交卷前新增黑名单仍须阻断")
    void blacklistStillBlocksSubmission() {
        verifyBlacklistStillBlocksSubmission();
    }
}
