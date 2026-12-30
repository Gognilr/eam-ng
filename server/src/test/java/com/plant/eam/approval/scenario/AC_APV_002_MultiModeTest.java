package com.plant.eam.approval.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.approval.api.ApprovalCompleted;
import com.plant.eam.approval.api.ApprovalResult;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import com.plant.eam.support.DemoScenarioSupport.TestUser;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
        assertDeliveredOnce(allDocId);
        assertDeliveredOnce(anyDocId);
    }

    private void assertDeliveredOnce(UUID doc) {
        org.awaitility.Awaitility.await()
                .untilAsserted(
                        () -> {
                            var receipt =
                                    jdbcTemplate.queryForMap(
                                            "select listener_id,status,completion_date from sys.event_publication where event_type=? and serialized_event::jsonb->>'docId'=?",
                                            ApprovalCompleted.class.getName(),
                                            doc.toString());
                            assertThat(receipt.get("listener_id").toString())
                                    .contains("DemoApprovalEventListener.onApprovalCompleted");
                            assertThat(receipt).containsEntry("status", "COMPLETED");
                            assertThat(receipt.get("completion_date")).isNotNull();
                            assertThat(
                                            jdbcTemplate.queryForObject(
                                                    "select count(*) from sys.aud_log where doc_id=? and action=?",
                                                    Long.class,
                                                    doc,
                                                    "demo.request.approval-completed"))
                                    .isOne();
                        });
    }

    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactions;
    @Autowired FailedEventPublications failures;

    @Test
    @DisplayName("AC-APV-002 按原单据与闸门登记全部订阅，发布事务回滚不留投递")
    void routesBeforeRegistrationAndRollsBack() {
        route("EQUIP_CHANGE", "APPROVAL", "EquipmentChangeApprovalListener");
        route("EQUIP_CHANGE", "OTHER");
        route("CONTRACTOR_ADMISSION", "APPROVAL", "AdmissionCompletion");
        route("ENTRY_PERMIT", "REVIEW", "GateCompletion");
        route("MATERIAL_PASS", "REVIEW", "GateCompletion");
        route("DEMO_REQ", "APPROVAL", "DemoApprovalEventListener");
        route("HAZARD", "APPROVAL", "GovernanceDesk");
        route("DRAWING", "APPROVAL", "Drawings");
        route("KB_DOC", "APPROVAL", "Publication");
        route("WO", "APPROVAL", "WorkOrderApproval");
        route("MOC", "APPROVAL", "ChangeManagement");
        for (var type : java.util.List.of("PROC", "MAINT_PLAN", "PLAN_CHANGE", "PM_DEFERRAL"))
            route(type, "APPROVAL", "ReviewGate");
        route("PROJECT", "APPROVAL", "Engineering");
        route("PROJECT", "PSSR", "Engineering", "TurnaroundRecords");
        route("PROJECT", "SCOPE", "Engineering", "TurnaroundRecords");
        route("PRJ_CHANGE", "APPROVAL", "ProjectChanges");
        route("MONTHLY_REPORT", "APPROVAL", "MonthlyReports");
        route("RELAY_SETTING", "APPROVAL", "SettingActions");
    }

    private void route(String type, String gate, String... expected) {
        var event =
                new ApprovalCompleted(
                        UUID.randomUUID(),
                        type,
                        UUID.randomUUID(),
                        gate,
                        ApprovalResult.APPROVED,
                        null);
        String sql =
                "select listener_id from sys.event_publication where event_type=? and serialized_event::jsonb->>'docId'=?";
        new TransactionTemplate(transactions)
                .executeWithoutResult(
                        tx -> {
                            events.publishEvent(event);
                            var receivers =
                                    jdbcTemplate.queryForList(
                                            sql,
                                            String.class,
                                            ApprovalCompleted.class.getName(),
                                            event.docId().toString());
                            assertThat(receivers)
                                    .as("%s / %s", type, gate)
                                    .hasSize(expected.length);
                            for (String receiver : expected)
                                assertThat(receivers)
                                        .anyMatch(name -> name.contains("." + receiver + "."));
                            tx.setRollbackOnly();
                        });
        assertThat(
                        jdbcTemplate.queryForList(
                                sql,
                                String.class,
                                ApprovalCompleted.class.getName(),
                                event.docId().toString()))
                .isEmpty();
    }

    @Test
    @DisplayName("AC-APV-002 旧登记按原监听标识重投，非本类单据不办理也不遗留处理中记录")
    void replayLegacyRegistration() {
        var id = UUID.randomUUID();
        var event =
                new ApprovalCompleted(
                        UUID.randomUUID(),
                        "EQUIP_MASTER",
                        UUID.randomUUID(),
                        "APPROVAL",
                        ApprovalResult.APPROVED,
                        null);
        var listener =
                "com.plant.eam.demo.app.DemoApprovalEventListener.onApprovalCompleted(com.plant.eam.approval.api.ApprovalCompleted)";
        String payload = objectMapper.writeValueAsString(event);
        jdbcTemplate.update(
                "insert into sys.event_publication(id,listener_id,event_type,serialized_event,publication_date,status,completion_attempts) values (?,?,?,?,?,'FAILED',1)",
                id,
                listener,
                ApprovalCompleted.class.getName(),
                payload,
                java.time.OffsetDateTime.now(clock));
        failures.resubmit(
                ResubmissionOptions.defaults()
                        .withMinAge(java.time.Duration.ZERO)
                        .withFilter(p -> p.getIdentifier().equals(id)));
        org.awaitility.Awaitility.await()
                .untilAsserted(
                        () ->
                                assertThat(
                                                jdbcTemplate.queryForMap(
                                                        "select status,completion_date,serialized_event from sys.event_publication where id=?",
                                                        id))
                                        .containsEntry("status", "COMPLETED")
                                        .containsEntry("serialized_event", payload)
                                        .hasEntrySatisfying(
                                                "completion_date",
                                                value -> assertThat(value).isNotNull()));
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Long.class,
                                event.docId()))
                .isZero();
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
