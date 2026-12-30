package com.plant.eam.report.scenario;

import com.plant.eam.report.app.FreezeScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_RPT_009_FreezeTest extends FreezeScenarioFixture {
    @Test
    @DisplayName("AC-RPT-009 空期间也写期间锁，跨事务迟到的补录使冻结失败")
    void lockPeriod() {
        verifyLockPeriod();
    }

    @Test
    @DisplayName("AC-RPT-002 历史原件撤权拒绝读取，变化保留相同原件时可对比")
    void authorization() {
        verifyAuthorization();
    }

    @Test
    @DisplayName("AC-RPT-002 越界下载不得读取归档或调用打印")
    void revoked() {
        verifyRevoked();
    }
}
