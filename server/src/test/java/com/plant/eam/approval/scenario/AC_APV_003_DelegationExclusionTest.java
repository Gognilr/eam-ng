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
class AC_APV_003_DelegationExclusionTest extends DemoScenarioSupport {

    @Autowired private com.plant.eam.approval.app.ApproverResolver resolver;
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

        var strategy = objectMapper.createArrayNode();
        strategy.addObject()
                .put("type", "USERS")
                .putArray("userIds")
                .add(users.approverUserId().toString());
        var fallback = objectMapper.createArrayNode();
        var allow =
                resolver.resolve(
                        "DEMO_REQ",
                        strategy,
                        fallback,
                        false,
                        java.util.Map.of(),
                        users.authorUserId());
        assertThat(allow.users().getFirst().id()).isEqualTo(users.authorUserId());
        var exclude =
                resolver.resolve(
                        "DEMO_REQ",
                        strategy,
                        fallback,
                        true,
                        java.util.Map.of(),
                        users.authorUserId());
        assertThat(exclude.users()).extracting(u -> u.id()).doesNotContain(users.authorUserId());

        assertThat(exclude.delegatedFromUserIds()).doesNotContainKey(users.authorUserId());
        var other = createDemoUsers();
        fallback.addObject()
                .put("type", "USERS")
                .putArray("userIds")
                .add(other.approverUserId().toString());
        var backup =
                resolver.resolve(
                        "DEMO_REQ",
                        strategy,
                        fallback,
                        true,
                        java.util.Map.of(),
                        users.authorUserId());
        assertThat(backup.users()).extracting(u -> u.id()).containsExactly(other.approverUserId());
        assertThat(backup.nodeFallbackUsed()).isTrue();
    }

    @Test
    @DisplayName("AC-APV-003 已存在的不合规待办也不能由申请人办理")
    void staleTaskCannotBeSelfApproved() throws Exception {
        var users = createDemoUsers();
        var author = login(users.authorUsername(), users.authorPassword());
        var id = createRequest(users, author);
        var approver = login(users.approverUsername(), users.approverPassword());
        var now = OffsetDateTime.now(clock);
        mockMvc.perform(
                        post("/api/v1/approval/delegations")
                                .session(approver)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                new CreateDelegationRequest(
                                                        users.authorUserId(),
                                                        java.util.List.of("DEMO_REQ"),
                                                        now.minusMinutes(1),
                                                        now.plusHours(1),
                                                        "测试委托"))))
                .andExpect(status().is2xxSuccessful());
        submit(author, id);
        var task = pendingTaskId(users.authorUserId());
        // 在隔离库模拟旧委托留下的待办，开启回避。最后恢复原测试流程定义。
        UUID flow =
                jdbcTemplate.queryForObject(
                        "select flow_version_id from wf.apv_instance where doc_id=?",
                        UUID.class,
                        id);
        String definition =
                jdbcTemplate.queryForObject(
                        "select definition::text from wf.apv_flow_version where id=?",
                        String.class,
                        flow);
        try {
            jdbcTemplate.update(
                    "update wf.apv_flow_version set definition=jsonb_set(definition,'{nodes,0,excludeApplicant}','true') where id=?",
                    flow);

            mockMvc.perform(
                            post("/api/v1/approval/tasks/{id}/actions/approve", task)
                                    .session(author)
                                    .with(
                                            org.springframework.security.test.web.servlet.request
                                                    .SecurityMockMvcRequestPostProcessors.csrf())
                                    .contentType("application/json")
                                    .content(
                                            objectMapper.writeValueAsString(
                                                    java.util.Map.of(
                                                            "version",
                                                            approvalTaskVersion(task),
                                                            "opinion",
                                                            "测试"))))
                    .andExpect(status().isNotFound());
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select status from wf.apv_task where id=?",
                                    String.class,
                                    task))
                    .isEqualTo("PENDING");
            assertThat(
                            jdbcTemplate.queryForObject(
                                    "select status from wf.apv_instance where doc_id=?",
                                    String.class,
                                    id))
                    .isEqualTo("RUNNING");
        } finally {
            jdbcTemplate.update(
                    "update wf.apv_flow_version set definition=?::jsonb where id=?",
                    definition,
                    flow);
        }
    }
}
