package com.plant.eam.feature.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.app.FeatureManagementService.ModuleOption;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
class AC_FEATURE_001_SwitchAccessTest extends DemoScenarioSupport {
    private static final String MODULES = "/api/v1/feature/modules";

    private byte[] load(MockHttpSession session, String path) throws Exception {
        return mockMvc.perform(get(MODULES + path).session(session))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray();
    }

    private Map<String, ModuleOption> options(MockHttpSession session) throws Exception {
        return Arrays.stream(
                        objectMapper.readValue(load(session, "/switches"), ModuleOption[].class))
                .collect(Collectors.toMap(ModuleOption::code, Function.identity()));
    }

    @Test
    @Transactional
    @DisplayName("AC-FEATURE-001 仅查看者不能操作，许可与上报缺启用依据时直接提交也无效")
    void noActivationWithoutEvidence() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.approverUserId(), "ops:module:view");
        grantUserPermission(users.authorUserId(), "ops:module:view");
        grantUserPermission(users.authorUserId(), "ops:module:toggle");
        var viewer = login(users.approverUsername(), users.approverPassword());
        var operator = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get(MODULES + "/switches").session(viewer))
                .andExpect(status().isForbidden());
        var before = options(operator);
        assertThat(before).containsOnlyKeys("hazard.risk", "hazard.act", "permit", "submission");
        assertThat(before.get("hazard.risk").availableActions()).containsExactly("disable");
        assertThat(before.get("hazard.act").availableActions()).containsExactly("disable");
        for (String code : new String[] {"permit", "submission"}) {
            var option = before.get(code);
            assertThat(option.enabled()).isFalse();
            assertThat(option.blocked()).isNotBlank();
            assertThat(option.availableActions()).isEmpty();
            var history = load(viewer, "/" + code + "/logs");
            var request =
                    objectMapper.writeValueAsBytes(
                            new ModuleToggleCommand("虚构联验", option.version()));
            mockMvc.perform(
                            post(MODULES + "/{code}/actions/enable", code)
                                    .session(viewer)
                                    .with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(request))
                    .andExpect(status().isForbidden());
            mockMvc.perform(
                            post(MODULES + "/{code}/actions/enable", code)
                                    .session(operator)
                                    .with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(request))
                    .andExpect(status().isConflict());
            assertThat(options(operator)).isEqualTo(before);
            assertThat(load(viewer, "/" + code + "/logs")).isEqualTo(history);
        }
    }
}
