package com.plant.eam.feature.scenario;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.feature.app.ExtensionRegistryTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AC_FEATURE_002_MultipleProvidersTest {

    @Test
    @DisplayName("AC-FEATURE-002 同一扩展点声明多个提供方时启动校验失败")
    void rejectsMultipleProviderDeclarations() {
        assertThatThrownBy(ExtensionRegistryTestSupport::duplicateProviderStartup)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("扩展点存在多个模块提供方");
    }
}
