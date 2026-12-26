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

    @Test
    @DisplayName("AC-APV-005 仅第一实例办理人不得凭该资格读到同单其他实例")
    void singleInstanceHistory() throws Exception {
        var main = createDemoUsers();
        var other = createDemoUsers();
        var firstAuthor = login(main.authorUsername(), main.authorPassword());
        var secondAuthor = login(other.authorUsername(), other.authorPassword());
        var reader = login(main.approverUsername(), main.approverPassword());
        var first = createRequest(main, firstAuthor);
        var second = createRequest(other, secondAuthor);
        submit(firstAuthor, first);
        submit(secondAuthor, second);
        // 构造一份已结束历史及一份新实例。历史办理人未取得第二张单据的参与授权。
        var historical =
                jdbcTemplate.queryForObject(
                        "select id from wf.apv_instance where doc_id=?", UUID.class, first);
        jdbcTemplate.update(
                "update wf.apv_instance set status='RETURNED',ended_at=started_at,doc_id=? where id=?",
                second,
                historical);
        jdbcTemplate.update(
                "update wf.apv_task set status='DONE',action='RETURN',done_at=created_at where instance_id=?",
                historical);
        grantUserPermission(other.authorUserId(), "sys:flow:edit");
        var admin = login(other.authorUsername(), other.authorPassword());
        jdbcTemplate.update(
                "update wf.apv_task set due_at=created_at where id=?",
                pendingTaskIdForDocument(second));
        var stuck =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/approval/admin/stuck")
                                        .session(admin))
                        .andExpect(
                                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                        .status()
                                        .isOk())
                        .andReturn();
        assertThat(stuck.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .contains(second.toString(), "超过处理时限");
        var firstOnly = readHistory(reader, second);
        assertThat(firstOnly.size()).isOne();
        assertThat(firstOnly.get(0).get("instanceId").asString()).isEqualTo(historical.toString());
        assertThat(readHistory(secondAuthor, second).size()).isEqualTo(2);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.apv_action_log a join wf.apv_instance i on i.id=a.instance_id where i.doc_id=?",
                                Integer.class,
                                second))
                .isEqualTo(2);
    }

    private tools.jackson.databind.JsonNode readHistory(MockHttpSession session, UUID id)
            throws Exception {
        var received =
                mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/api/v1/approval/history")
                                        .session(session)
                                        .param("docType", "DEMO_REQ")
                                        .param("docId", id.toString()))
                        .andExpect(
                                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                        .status()
                                        .isOk())
                        .andReturn();
        return objectMapper.readTree(received.getResponse().getContentAsByteArray());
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
