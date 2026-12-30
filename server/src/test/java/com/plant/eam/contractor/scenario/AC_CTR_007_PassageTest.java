package com.plant.eam.contractor.scenario;

import com.plant.eam.contractor.app.PassageScenarioFixture;
import com.plant.eam.support.DemoIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
class AC_CTR_007_PassageTest extends PassageScenarioFixture {
    @Test
    @DisplayName("AC-CTR-007 两证同组，回执重放不重发，末证撤销才移除")
    void twoBadges() {
        verifyTwoBadges();
    }

    @Test
    @DisplayName("AC-CTR-008 断线降级，恢复只重排待交付记录")
    void outage() {
        verifyOutage();
    }

    @Test
    @DisplayName("AC-CTR-013 重放、跨日迟传及撤证不伪造离场")
    void replay() {
        verifyReplay();
    }
}
