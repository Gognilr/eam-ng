package com.plant.eam.feature.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.api.RequiresModule;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleDictionaryTypeDef;
import com.plant.eam.common.module.ModuleDocTypeDef;
import com.plant.eam.common.module.ModuleExtensionDef;
import com.plant.eam.common.module.ModuleJobDef;
import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.common.module.ModuleNotifyEventDef;
import com.plant.eam.common.module.ModulePermissionDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.ModuleSyncDatasetDef;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.feature.api.ModuleStateView;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.app.FeatureManagementService;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@DemoIntegrationTest
@Import(AC_FEATURE_001_ModuleToggleAuditAndGateTest.ToggleModuleConfiguration.class)
class AC_FEATURE_001_ModuleToggleAuditAndGateTest extends DemoScenarioSupport {

    private static final String MODULE_CODE = "feature-test-toggle";

    @Autowired private FeatureManagementService service;
    @Autowired private ModuleStatusApi moduleStatusApi;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MockMvc mockMvc;

    @Test
    @DisplayName("AC-FEATURE-001 可关闭模块记录影响、原因、审计并按状态隐藏接口")
    void toggleWritesAuditAndGatesEndpoints() throws Exception {
        ModuleStateView state = state();
        UUID operatorId = createDemoUsers().authorUserId();
        if (!state.enabled()) {
            state =
                    service.toggle(
                            MODULE_CODE,
                            true,
                            new ModuleToggleCommand("验收准备", state.version()),
                            operatorId);
        }
        int auditCountBefore =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.aud_log where module_code = 'feature' and action = 'MODULE_DISABLE'",
                        Integer.class);

        ModuleStateView disabled =
                service.toggle(
                        MODULE_CODE,
                        false,
                        new ModuleToggleCommand("维护窗口", state.version()),
                        operatorId);

        assertThat(disabled.enabled()).isFalse();
        assertThat(moduleStatusApi.isEnabled(MODULE_CODE)).isFalse();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.mod_toggle_log where module_code = ? and action = 'DISABLE' and reason = '维护窗口' and operator_id = ?",
                                Integer.class,
                                MODULE_CODE,
                                operatorId))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where module_code = 'feature' and action = 'MODULE_DISABLE'",
                                Integer.class))
                .isEqualTo(auditCountBefore + 1);

        mockMvc.perform(
                        get("/api/v1/feature-test-toggle/availability")
                                .with(
                                        user(
                                                new UserPrincipal(
                                                        operatorId,
                                                        null,
                                                        null,
                                                        "test-operator",
                                                        false,
                                                        List.of("feature-test:read")))))
                .andExpect(status().isNotFound())
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getContentType())
                                        .contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE));

        ModuleStateView enabled =
                service.toggle(
                        MODULE_CODE,
                        true,
                        new ModuleToggleCommand("维护完成", disabled.version()),
                        operatorId);
        assertThat(enabled.enabled()).isTrue();
        assertThat(moduleStatusApi.isEnabled(MODULE_CODE)).isTrue();
        mockMvc.perform(
                        get("/api/v1/feature-test-toggle/availability")
                                .with(
                                        user(
                                                new UserPrincipal(
                                                        operatorId,
                                                        null,
                                                        null,
                                                        "test-operator",
                                                        false,
                                                        List.of("feature-test:read")))))
                .andExpect(status().isOk());
    }

    private ModuleStateView state() {
        return service.list().stream()
                .filter(module -> module.code().equals(MODULE_CODE))
                .findFirst()
                .orElseThrow();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ToggleModuleConfiguration {

        @Bean
        EamModule featureTestToggleModule() {
            return new EamModule() {
                @Override
                public String code() {
                    return MODULE_CODE;
                }

                @Override
                public String name() {
                    return "模块启停验收夹具";
                }

                @Override
                public Set<String> dependsOn() {
                    return Set.of();
                }

                @Override
                public boolean toggleable() {
                    return true;
                }

                @Override
                public List<ModulePermissionDef> permissions() {
                    return List.of();
                }

                @Override
                public List<ModuleMenuDef> menus() {
                    return List.of();
                }

                @Override
                public List<ModuleRuleSetTypeDef> ruleSetTypes() {
                    return List.of();
                }

                @Override
                public List<ModuleDictionaryTypeDef> dictionaryTypes() {
                    return List.of();
                }

                @Override
                public List<ModuleNotifyEventDef> notifyEvents() {
                    return List.of();
                }

                @Override
                public List<ModuleDocTypeDef> docTypes() {
                    return List.of();
                }

                @Override
                public List<ModuleJobDef> jobs() {
                    return List.of();
                }

                @Override
                public List<ModuleExtensionDef> extensions() {
                    return List.of();
                }

                @Override
                public List<ModuleSyncDatasetDef> syncDatasets() {
                    return List.of();
                }

                @Override
                public String degradationNote() {
                    return "模块停用期间不开放验收接口";
                }
            };
        }

        @Bean
        ToggleAvailabilityController toggleAvailabilityController() {
            return new ToggleAvailabilityController();
        }
    }

    @RestController
    @RequiresModule(MODULE_CODE)
    static class ToggleAvailabilityController {

        @GetMapping("/api/v1/feature-test-toggle/availability")
        String availability() {
            return "available";
        }
    }
}
