package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.inspection.domain.CheckRules;
import com.plant.eam.support.DemoIntegrationTest;

import org.junit.jupiter.api.*;

import java.util.UUID;

@DemoIntegrationTest
@DisplayName("AC-INSP-002 管理绑定前置，不能从 Web 或普通手机登记标签")
class AC_INSP_002_BindingTest extends AuthzScenarioSupport {
    @Test
    void browserPermissionDoesNotMakeItATerminal() throws Exception {
        var users = createDemoUsers();
        grantUserPermission(users.authorUserId(), "inspection:nfc:bind");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(
                        post("/mapi/v1/inspection/checkpoints/{id}/bind-nfc", UUID.randomUUID())
                                .with(
                                        req -> {
                                            req.setRemoteAddr("192.0.2.15");
                                            return req;
                                        })
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"version":0,"uid":"ABCD0123","opId":"%s"}
                                        """
                                                .formatted(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("IAM-007"));
    }

    @Test
    void onlyControlledDevices() {
        assertThat(CheckRules.controlled("PHONE", "PERSONAL")).isFalse();
        assertThat(CheckRules.controlled("EX_PHONE", "PERSONAL")).isTrue();
        assertThat(CheckRules.controlled("EX_PAD", "PERSONAL")).isFalse();
        assertThat(CheckRules.controlled("EX_PAD", "SHARED")).isTrue();
    }
}
