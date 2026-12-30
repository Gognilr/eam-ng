package com.plant.eam.asset.scenario;

import com.plant.eam.asset.app.AssetBootstrapScenarioFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_ASSET_004_AssetBootstrapTest extends AssetBootstrapScenarioFixture {
    @Test
    @DisplayName("AC-ASSET-004 T13 空值和零不同，禁止舍入负数和超精度数量")
    void quantities() {
        verifyQuantities();
    }

    @Test
    @DisplayName("AC-ASSET-004 管道模板拒绝缺少技术特性和普通设备的表")
    void pipeline() {
        verifyPipeline();
    }
}
