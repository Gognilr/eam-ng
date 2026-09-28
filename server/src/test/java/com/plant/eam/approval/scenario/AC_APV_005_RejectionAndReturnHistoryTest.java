package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_APV_005_RejectionAndReturnHistoryTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-APV-005 驳回和退回结束当前实例并保留审批动作历史")
    void rejectionAndReturnKeepApprovalHistory() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());

        UUID rejectedDocId = createRequest(users, author);
        submit(author, rejectedDocId);
        UUID rejectedTaskId = pendingTaskIdForDocument(rejectedDocId);
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/reject", rejectedTaskId)
                                .session(approver)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(rejectedTaskId),
                                                        "opinion",
                                                        "验收驳回原因"))))
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getStatus())
                                        .withFailMessage(result.getResponse().getContentAsString())
                                        .isBetween(200, 299));

        assertThat(instanceStatus(rejectedDocId)).isEqualTo("REJECTED");
        assertThat(actions(rejectedDocId)).containsExactlyInAnyOrder("SUBMIT", "REJECT");

        UUID returnedDocId = createRequest(users, author);
        submit(author, returnedDocId);
        UUID returnedTaskId = pendingTaskIdForDocument(returnedDocId);
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/return", returnedTaskId)
                                .session(approver)
                                .with(
                                        org.springframework.security.test.web.servlet.request
                                                .SecurityMockMvcRequestPostProcessors.csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(returnedTaskId),
                                                        "targetNodeCode",
                                                        "APPLICANT",
                                                        "opinion",
                                                        "请补充资料后重新提交"))))
                .andExpect(
                        result ->
                                assertThat(result.getResponse().getStatus())
                                        .withFailMessage(result.getResponse().getContentAsString())
                                        .isBetween(200, 299));

        assertThat(instanceStatus(returnedDocId)).isEqualTo("RETURNED");
        assertThat(actions(returnedDocId)).containsExactlyInAnyOrder("SUBMIT", "RETURN");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select ? = any(a.target_user_ids) from wf.apv_action_log a join wf.apv_instance i on i.id = a.instance_id where i.doc_id = ? and a.action = 'RETURN'",
                                Boolean.class,
                                users.authorUserId(),
                                returnedDocId))
                .isTrue();
    }

    private UUID pendingTaskIdForDocument(UUID docId) {
        return jdbcTemplate.queryForObject(
                "select t.id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where i.doc_type = 'DEMO_REQ' and i.doc_id = ? and t.status = 'PENDING'",
                UUID.class,
                docId);
    }

    private String instanceStatus(UUID docId) {
        return jdbcTemplate.queryForObject(
                "select status from wf.apv_instance where doc_type = 'DEMO_REQ' and doc_id = ?",
                String.class,
                docId);
    }

    private java.util.List<String> actions(UUID docId) {
        return jdbcTemplate.query(
                "select a.action from wf.apv_action_log a join wf.apv_instance i on i.id = a.instance_id where i.doc_type = 'DEMO_REQ' and i.doc_id = ? order by a.occurred_at, a.id",
                (rs, rowNum) -> rs.getString("action"),
                docId);
    }
}
