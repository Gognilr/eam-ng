package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.plant.eam.audit.api.AuditChainResult;
import com.plant.eam.audit.api.AuditVerificationApi;
import com.plant.eam.audit.app.AuditHashService;
import com.plant.eam.notify.api.NotifyStreamApi;
import com.plant.eam.notify.api.NotifyStreamEvent;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_DEMO_008_NotifyAuditTest extends DemoScenarioSupport {

    @Autowired private NotifyStreamApi notifyStreamApi;
    @Autowired private AuditVerificationApi auditVerificationApi;
    @Autowired private AuditHashService auditHashService;

    @Test
    @DisplayName("AC-DEMO-008 业务事件写站内消息、推送 SSE，审计链可检出篡改")
    void businessEventsNotifyAndAuditChainDetectsTampering() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        MockHttpSession approver = login(users.approverUsername(), users.approverPassword());
        List<NotifyStreamEvent> pushed = new CopyOnWriteArrayList<>();
        notifyStreamApi.subscribe(users.authorUserId(), pushed::add);
        var docId = createRequest(users, author);
        submit(author, docId);
        var taskId = pendingTaskId(users.approverUserId());
        approve(approver, taskId);
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(
                        () ->
                                assertThat(
                                                jdbcTemplate.queryForObject(
                                                        "select status from demo.demo_request where id = ?",
                                                        String.class,
                                                        docId))
                                        .isEqualTo("APPROVED"));

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.ntf_message where doc_type = 'DEMO_REQ' and doc_id = ?",
                                Integer.class,
                                docId))
                .isPositive();
        assertThat(pushed).anyMatch(event -> event.type().equals("notify.message"));

        auditHashService.sealPending();
        AuditChainResult beforeTampering = auditVerificationApi.verifyAll();
        assertThat(beforeTampering.valid()).isTrue();
        assertThat(beforeTampering.checkedRecords()).isPositive();

        UUID auditId =
                jdbcTemplate.queryForObject(
                        "select id from sys.aud_log where doc_type = 'DEMO_REQ' and doc_id = ? order by logged_at desc limit 1",
                        UUID.class,
                        docId);
        jdbcTemplate.update("update sys.aud_log set summary = ? where id = ?", "被篡改的摘要", auditId);
        AuditChainResult afterTampering = auditVerificationApi.verifyAll();
        assertThat(afterTampering.valid()).isFalse();
        assertThat(afterTampering.firstInvalidRecordId()).isEqualTo(auditId);
    }
}
