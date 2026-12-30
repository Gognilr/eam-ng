package com.plant.eam.feature.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.SwitchAccess;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.app.FeatureManagementService;
import com.plant.eam.integration.app.IntegrationConfigurationService;
import com.plant.eam.support.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-FEATURE-001 核准和接入条件")
class AC_FEATURE_001_ManagedOptionsTest extends PostgresTestSupport {
    @Autowired FeatureManagementService modules;
    @Autowired IntegrationConfigurationService integrations;
    @MockitoBean SwitchAccess access;

    @Test
    void noProofNoActivation() {
        var actor = UUID.randomUUID();
        when(access.require("ops:module:toggle")).thenReturn(actor);
        var option =
                modules.options().stream()
                        .filter(v -> v.code().equals("permit"))
                        .findFirst()
                        .orElseThrow();
        assertThat(option.enabled()).isFalse();
        assertThat(option.availableActions()).isEmpty();
        assertThatThrownBy(
                        () ->
                                modules.toggle(
                                        "permit",
                                        true,
                                        new ModuleToggleCommand("无核准", option.version()),
                                        actor))
                .isInstanceOf(BizException.class);
    }

    @Test
    void missingConnectionAndStaleVersion() {
        var actor = UUID.randomUUID();
        when(access.require("ops:integration:edit")).thenReturn(actor);
        var option =
                integrations.options().stream()
                        .filter(v -> v.code().equals("U8"))
                        .findFirst()
                        .orElseThrow();
        assertThat(option.availableActions()).isEmpty();
        assertThatThrownBy(() -> integrations.switchState("U8", true, option.version() + 1))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> integrations.switchState("U8", true, option.version()))
                .isInstanceOf(BizException.class);
        assertThat(integrations.options()).contains(option);
    }
}
