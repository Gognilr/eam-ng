package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.approval.web.ApprovalDelegationController.CreateDelegationRequest;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_APV_003_DelegationAssignmentTest extends DemoScenarioSupport {

    @Autowired private UserQueryApi userQueryApi;

    @Test
    @DisplayName("AC-APV-003 委托有效期间新建审批任务由被委托人办理并保留委托人")
    void newTaskUsesActiveDelegateAndRecordsDelegator() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        var docId = createRequest(users, author);
        OffsetDateTime now = OffsetDateTime.now(clock);
        assertThat(users.authorUserId()).isNotEqualTo(users.approverUserId());
        assertThat(userQueryApi.user(users.authorUserId()))
                .hasValueSatisfying(user -> assertThat(user.active()).isTrue());
        assertThat(userQueryApi.user(users.approverUserId()))
                .hasValueSatisfying(user -> assertThat(user.active()).isTrue());
        assertThat(now.minusMinutes(1)).isBefore(now.plusHours(1));
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/v1/iam/auth/me")
                                .session(approver))
                .andExpect(status().isOk())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$.id")
                                .value(users.approverUserId().toString()));
        String delegationBody =
                objectMapper.writeValueAsString(
                        new CreateDelegationRequest(
                                users.authorUserId(),
                                java.util.List.of("DEMO_REQ"),
                                now.minusMinutes(1),
                                now.plusHours(1),
                                "请假委托"));
        CreateDelegationRequest decodedDelegation =
                objectMapper.readValue(delegationBody, CreateDelegationRequest.class);
        assertThat(decodedDelegation.toUserId()).isEqualTo(users.authorUserId());
        assertThat(decodedDelegation.startAt()).isBefore(decodedDelegation.endAt());
        mockMvc.perform(
                        post("/api/v1/approval/delegations")
                                .session(approver)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(delegationBody))
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getStatus())
                                        .withFailMessage(result.getResponse().getContentAsString())
                                        .isBetween(200, 299));

        submit(author, docId);

        UUID delegatedTaskId = pendingTaskId(users.authorUserId());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select delegated_from_user_id from wf.apv_task where id = ?",
                                UUID.class,
                                delegatedTaskId))
                .isEqualTo(users.approverUserId());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where i.doc_id = ? and t.assignee_user_id = ? and t.status = 'PENDING'",
                                Integer.class,
                                docId,
                                users.approverUserId()))
                .isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select delegated_from_user_id from wf.apv_task where id = ?",
                                UUID.class,
                                delegatedTaskId))
                .isEqualTo(users.approverUserId());
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/v1/approval/todo")
                                .session(author))
                .andExpect(status().isOk())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$.items[0].delegatedFromUserName")
                                .value("EMP_B_" + getUsernameSuffix(users.approverUsername())));
    }

    private String getUsernameSuffix(String username) {
        return username.substring("demo-approver-".length());
    }
}
