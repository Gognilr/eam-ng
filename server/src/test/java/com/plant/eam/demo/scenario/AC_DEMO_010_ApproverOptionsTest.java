package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.iam.api.UserOptionRef;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

@DemoIntegrationTest
class AC_DEMO_010_ApproverOptionsTest extends DemoScenarioSupport {

    @Autowired private UserQueryApi userQueryApi;
    @Autowired private PermissionApi permissionApi;

    @Test
    @DisplayName("AC-DEMO-010 审批人选项仅返回启用且有审批权限的账号")
    void approverOptionsAreNarrowAndPermissionProtected() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());

        MvcResult options =
                mockMvc.perform(get("/api/v1/demo/approvers").session(author))
                        .andExpect(status().isOk())
                        .andReturn();

        var returnedOptions = objectMapper.readTree(options.getResponse().getContentAsString());
        assertThat(returnedOptions).allSatisfy(option -> assertThat(option.size()).isEqualTo(3));
        assertThat(returnedUserIds(returnedOptions))
                .contains(users.approverUserId())
                .isEqualTo(currentApproverIds());

        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        mockMvc.perform(get("/api/v1/demo/approvers").session(approver))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("COMMON-403"));

        jdbcTemplate.update(
                "update sys.iam_user set status = 'DISABLED', version = version + 1 where id = ?",
                users.approverUserId());
        MvcResult afterDisable =
                mockMvc.perform(get("/api/v1/demo/approvers").session(author))
                        .andExpect(status().isOk())
                        .andReturn();
        assertThat(
                        returnedUserIds(
                                objectMapper.readTree(
                                        afterDisable.getResponse().getContentAsString())))
                .doesNotContain(users.approverUserId())
                .isEqualTo(currentApproverIds());
    }

    private Set<UUID> currentApproverIds() {
        return userQueryApi.activeUserOptions().stream()
                .filter(user -> permissionApi.has(user.id(), "demo:request:approve"))
                .map(UserOptionRef::id)
                .collect(Collectors.toSet());
    }

    private Set<UUID> returnedUserIds(tools.jackson.databind.JsonNode options) {
        Set<UUID> ids = new HashSet<>();
        options.forEach(option -> ids.add(UUID.fromString(option.get("id").asString())));
        return ids;
    }
}
