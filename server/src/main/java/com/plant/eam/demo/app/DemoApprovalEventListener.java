package com.plant.eam.demo.app;

import com.plant.eam.approval.api.ApprovalCompleted;
import com.plant.eam.approval.api.ApprovalDelivery;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.lifecycle.api.StateLogApi;
import com.plant.eam.lifecycle.api.StateLogEntry;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "test"})
public class DemoApprovalEventListener {

    private final JdbcTemplate jdbcTemplate;
    private final StateLogApi stateLogApi;
    private final AuditApi auditApi;
    private final Clock clock;

    public DemoApprovalEventListener(
            JdbcTemplate jdbcTemplate, StateLogApi stateLogApi, AuditApi auditApi, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.stateLogApi = stateLogApi;
        this.auditApi = auditApi;
        this.clock = clock;
    }

    @ApplicationModuleListener(
            condition = ApprovalDelivery.REPLAY_OR + "#p0.docType() == 'DEMO_REQ'")
    public void onApprovalCompleted(ApprovalCompleted event) {
        if (!"DEMO_REQ".equals(event.docType())) {
            return;
        }
        String targetState = event.result().name();
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update demo.demo_request set status = ?, updated_at = ?, version = version + 1 where id = ? and status = 'PENDING_APPROVAL'",
                        targetState,
                        now,
                        event.docId());
        if (updated == 0) {
            return;
        }
        stateLogApi.append(
                new StateLogEntry(
                        "DEMO_REQ",
                        event.docId(),
                        "PENDING_APPROVAL",
                        targetState,
                        event.result().name(),
                        false,
                        true,
                        event.lastOpinion(),
                        null,
                        null,
                        null,
                        now));
        auditApi.log(
                new AuditCommand(
                        "BUSINESS",
                        "demo.request.approval-completed",
                        "demo",
                        "DEMO_REQ",
                        event.docId(),
                        null,
                        null,
                        "示例单据审批流程已完成",
                        java.util.Map.of("result", event.result().name())));
    }
}
