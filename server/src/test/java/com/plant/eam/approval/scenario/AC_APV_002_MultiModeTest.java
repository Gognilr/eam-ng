package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import com.plant.eam.support.DemoScenarioSupport.TestUser;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
class AC_APV_002_MultiModeTest extends DemoScenarioSupport {

    @Test
    @DisplayName("AC-APV-002 会签等待全部人员，或签在首位同意后取消其他待办")
    void allAndAnyModesKeepEngineAndApprovalTasksInSync() throws Exception {
        DemoUsers users = createDemoUsers();
        TestUser extraApprover = createAdditionalApprover();
        for (String permission :
                java.util.List.of("sys:flow:view", "sys:flow:edit", "sys:flow:publish")) {
            grantUserPermission(users.approverUserId(), permission);
        }
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        MockHttpSession thirdApprover = login(extraApprover.username(), extraApprover.password());

        UUID allDocId = startWithMode(users, extraApprover, author, approver, "ALL");
        UUID authorTask = pendingTaskIdForDocument(allDocId, users.authorUserId());
        UUID approverTask = pendingTaskIdForDocument(allDocId, users.approverUserId());
        UUID thirdApproverTask = pendingTaskIdForDocument(allDocId, extraApprover.userId());
        approve(author, authorTask);
        assertThat(instanceStatus(allDocId)).isEqualTo("RUNNING");
        assertThat(pendingCount(allDocId)).isEqualTo(2);
        approve(approver, approverTask);
        assertThat(instanceStatus(allDocId)).isEqualTo("RUNNING");
        assertThat(pendingCount(allDocId)).isEqualTo(1);
        approve(thirdApprover, thirdApproverTask);
        assertThat(instanceStatus(allDocId)).isEqualTo("APPROVED");

        UUID anyDocId = startWithMode(users, extraApprover, author, approver, "ANY");
        UUID firstTask = pendingTaskIdForDocument(anyDocId, users.authorUserId());
        approve(author, firstTask);
        assertThat(instanceStatus(anyDocId)).isEqualTo("APPROVED");
        assertThat(pendingCount(anyDocId)).isZero();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from wf.apv_task where instance_id = (select id from wf.apv_instance where doc_type = 'DEMO_REQ' and doc_id = ?) and status = 'CANCELLED'",
                                Integer.class,
                                anyDocId))
                .isEqualTo(2);
    }

    private UUID startWithMode(
            DemoUsers users,
            TestUser extraApprover,
            MockHttpSession author,
            MockHttpSession flowAdmin,
            String multiMode)
            throws Exception {
        ObjectNode definition = flowDefinition(flowAdmin, "DEMO_SINGLE_APPROVAL");
        ObjectNode node = (ObjectNode) definition.path("nodes").get(0);
        node.put("multiMode", multiMode);
        node.put("excludeApplicant", false);
        node.set(
                "approvers",
                strategies(users.authorUserId(), users.approverUserId(), extraApprover.userId()));
        node.set("fallback", strategies(users.approverUserId()));
        publishFlow(flowAdmin, definition);

        UUID docId = createRequest(users, author);
        submit(author, docId);
        assertThat(pendingCount(docId)).isEqualTo(3);
        return docId;
    }

    private ArrayNode strategies(UUID... userIds) {
        ObjectNode strategy = objectMapper.createObjectNode();
        strategy.put("type", "USERS");
        ArrayNode ids = strategy.putArray("userIds");
        for (UUID userId : userIds) ids.add(userId.toString());
        return objectMapper.createArrayNode().add(strategy);
    }

    private UUID pendingTaskIdForDocument(UUID docId, UUID assigneeId) {
        return jdbcTemplate.queryForObject(
                "select t.id from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where i.doc_type = 'DEMO_REQ' and i.doc_id = ? and t.assignee_user_id = ? and t.status = 'PENDING'",
                UUID.class,
                docId,
                assigneeId);
    }

    private int pendingCount(UUID docId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from wf.apv_task t join wf.apv_instance i on i.id = t.instance_id where i.doc_type = 'DEMO_REQ' and i.doc_id = ? and t.status = 'PENDING'",
                Integer.class,
                docId);
    }

    private String instanceStatus(UUID docId) {
        return jdbcTemplate.queryForObject(
                "select status from wf.apv_instance where doc_type = 'DEMO_REQ' and doc_id = ?",
                String.class,
                docId);
    }
}
