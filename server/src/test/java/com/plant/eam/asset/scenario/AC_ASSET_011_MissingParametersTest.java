package com.plant.eam.asset.scenario;

import com.plant.eam.asset.app.MissingParametersScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_ASSET_011_MissingParametersTest extends MissingParametersScenarioFixture {
    @Test
    @DisplayName("AC-ASSET-011 原版必填的成对参数必须两侧齐全，零和否不是缺项")
    void sides() {
        verifySides();
    }

    @Test
    @DisplayName("AC-ASSET-011 新必填不把同编码异单位的原值当作新值，原版缺项不重复计数")
    void meanings() {
        verifyMeanings();
    }
}
