package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
class AC_APV_004_AdministratorFallbackTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-APV-004 审批人解析为空时由审批管理员接管并收到告警")
    void unresolvedApproversAreAssignedToConfiguredApprovalAdministrator() throws Exception {
        DemoUsers users = createDemoUsers();
        grantUserPermission(users.approverUserId(), "sys:flow:view");
        grantUserPermission(users.approverUserId(), "sys:flow:edit");
        grantUserPermission(users.approverUserId(), "sys:flow:publish");
        grantUserPermission(users.approverUserId(), "sys:flow:admin");
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession administrator = login(users.approverUsername(), users.approverPassword());

        mockMvc.perform(get("/api/v1/approval/admin/users/options").session(author))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isForbidden());
        mockMvc.perform(get("/api/v1/approval/admin/users/options").session(administrator))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isOk())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$[?(@.id == '%s')].username", users.authorUserId())
                                .exists())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$[?(@.id == '%s')].displayName", users.approverUserId())
                                .exists());

        ObjectNode definition = flowDefinition(administrator, "DEMO_SINGLE_APPROVAL");
        ObjectNode node = (ObjectNode) definition.path("nodes").get(0);
        node.set("approvers", userStrategy(UUID.randomUUID()));
        node.set("fallback", userStrategy(UUID.randomUUID()));
        publishFlow(administrator, definition);

        UUID docId = createRequest(users, author);
        submit(author, docId);
        UUID taskId = pendingTaskIdForDocument(docId);

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select assignee_user_id from wf.apv_task where id = ?",
                                UUID.class,
                                taskId))
                .isEqualTo(users.approverUserId());
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.apv_action_log a join wf.apv_instance i on i.id = a.instance_id where i.doc_id = ? and a.action = 'FALLBACK' and a.target_user_ids @> array[?]::uuid[]",
                                Integer.class,
                                docId,
                                users.approverUserId()))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_message where recipient_id = ? and event_code = 'approval.approver.fallback' and doc_type = 'DEMO_REQ' and doc_id = ?",
                                Integer.class,
                                users.approverUserId(),
                                docId))
                .isEqualTo(1);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where action = 'approval.approver.fallback' and doc_type = 'DEMO_REQ' and doc_id = ?",
                                Integer.class,
                                docId))
                .isEqualTo(1);

        jdbcTemplate.update(
                "update wf.apv_task set due_at = ? where id = ?",
                java.time.OffsetDateTime.now(clock).minusMinutes(1),
                taskId);
        mockMvc.perform(get("/api/v1/approval/admin/stuck").session(administrator))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isOk())
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$[0].taskId")
                                .value(taskId.toString()))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                                        "$[0].version")
                                .value(approvalTaskVersion(taskId)));
        mockMvc.perform(
                        post("/api/v1/approval/admin/tasks/{id}/actions/reassign", taskId)
                                .session(administrator)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        approvalTaskVersion(taskId),
                                                        "toUserId",
                                                        users.authorUserId(),
                                                        "reason",
                                                        "管理员接管后的任务重新分派"))))
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getStatus())
                                        .withFailMessage(
                                                "body=%s; exception=%s",
                                                result.getResponse().getContentAsString(),
                                                result.getResolvedException())
                                        .isEqualTo(200));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.apv_task where instance_id = (select instance_id from wf.apv_task where id = ?) and assignee_user_id = ? and status = 'PENDING'",
                                Integer.class,
                                taskId,
                                users.authorUserId()))
                .isEqualTo(1);
    }

    private ArrayNode userStrategy(UUID userId) {
        ObjectNode strategy = objectMapper.createObjectNode();
        strategy.put("type", "USERS");
        strategy.putArray("userIds").add(userId.toString());
        return objectMapper.createArrayNode().add(strategy);
    }

    private UUID pendingTaskIdForDocument(UUID docId) {
        return jdbcTemplate.queryForObject(
                "select t.id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where i.doc_type = 'DEMO_REQ' and i.doc_id = ? and t.status = 'PENDING'",
                UUID.class,
                docId);
    }
}
