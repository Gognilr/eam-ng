package com.plant.eam.feature.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.SwitchAccess;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.app.FeatureManagementService;
import com.plant.eam.inspection.api.RiskCheckPlanApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
class AC_FEATURE_001_ManagedSwitchTest extends DemoScenarioSupport {
    @Autowired FeatureManagementService modules;
    @MockitoBean SwitchAccess access;
    @MockitoBean RiskCheckPlanApi plans;
    private static final String RIGHT = "ops:module:toggle";
    private static final String RISK = "hazard.risk";

    private FeatureManagementService.ModuleOption option(String code) {
        return modules.options().stream()
                .filter(o -> o.code().equals(code))
                .findFirst()
                .orElseThrow();
    }

    @Test
    @Transactional
    @DisplayName("AC-FEATURE-001 独立开关按原版办理并回读，风险排查不牵连积分和隐患")
    void independentActions() {
        UUID actor = createDemoUsers().authorUserId();
        when(access.require(RIGHT)).thenReturn(actor);
        var act = option("hazard.act");
        var risk = option(RISK);
        assertThat(act.availableActions()).containsExactly("disable");
        assertThat(risk.availableActions()).containsExactly("disable");
        assertThat(option("permit").availableActions()).isEmpty();
        assertThat(option("submission").availableActions()).isEmpty();
        var stop = new ModuleToggleCommand("虚构停用", risk.version());
        var disabled = modules.toggle(RISK, false, stop, actor);
        verify(plans).pauseRisk(true, actor);
        assertThat(modules.isEnabled("hazard")).isTrue();
        assertThat(option("hazard.act")).isEqualTo(act);
        assertThat(option(RISK).availableActions()).containsExactly("enable");
        assertThat(disabled.version()).isEqualTo(risk.version() + 1);
        var restart = new ModuleToggleCommand("虚构恢复", disabled.version());
        modules.toggle(RISK, true, restart, actor);
        verify(plans).pauseRisk(false, actor);
        assertThat(option(RISK).enabled()).isTrue();
        modules.toggle(
                "hazard.act", false, new ModuleToggleCommand("虚构积分停用", act.version()), actor);
        assertThat(option("hazard.act").enabled()).isFalse();
        verifyNoMoreInteractions(plans);
        assertThatThrownBy(() -> modules.toggle(RISK, false, stop, actor))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-FEATURE-001 联动失败或提交前失权回滚模块和日志，再次按原版办理")
    void rollbackOnFailure() {
        UUID actor = createDemoUsers().authorUserId();
        when(access.require(RIGHT)).thenReturn(actor);
        var before = option(RISK);
        var logs = modules.logs(RISK);
        var command = new ModuleToggleCommand("虚构联动", before.version());
        doThrow(new IllegalStateException("虚构暂停失败")).doNothing().when(plans).pauseRisk(true, actor);
        assertThatThrownBy(() -> modules.toggle(RISK, false, command, actor))
                .isInstanceOf(IllegalStateException.class);
        assertThat(option(RISK)).isEqualTo(before);
        assertThat(modules.logs(RISK)).isEqualTo(logs);
        doNothing()
                .doThrow(new BizException(com.plant.eam.common.CommonErrors.ACCESS_DENIED))
                .doNothing()
                .when(access)
                .recheck(actor, RIGHT);
        assertThatThrownBy(() -> modules.toggle(RISK, false, command, actor))
                .isInstanceOf(BizException.class);
        verify(plans, times(2)).pauseRisk(true, actor);
        assertThat(option(RISK)).isEqualTo(before);
        assertThat(modules.logs(RISK)).isEqualTo(logs);
    }
}
