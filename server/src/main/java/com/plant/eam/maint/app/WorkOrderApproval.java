package com.plant.eam.maint.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.lifecycle.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Q-643 同一工单只消费匹配提交版本、真实审批完成的绑定。 */
@Component
public class WorkOrderApproval {
    private final JdbcTemplate db;
    private final ApprovalCompletionProofApi proofs;
    private final Clock clock;
    private final StateLogApi states;
    private final AuditApi audit;
    private final ObjectMapper json;
    private final WorkOrigins origins;

    public WorkOrderApproval(
            JdbcTemplate db,
            ApprovalCompletionProofApi proofs,
            Clock clock,
            StateLogApi states,
            AuditApi audit,
            ObjectMapper json,
            WorkOrigins origins) {
        this.origins = origins;
        this.db = db;
        this.proofs = proofs;
        this.clock = clock;
        this.states = states;
        this.audit = audit;
        this.json = json;
    }

    @ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'WO' and #p0.gateCode() == 'APPROVAL'")
    public void completed(ApprovalCompleted event) {
        if (!"WO".equals(event.docType())
                || !"APPROVAL".equals(event.gateCode())
                || event.result() == null) return;
        var id = event.docId();
        var versions =
                db.queryForList(
                        """
 select w.version from maint.work_order w join maint.wo_approval a on a.wo_id=w.id and a.version=w.version
 where w.id=? and a.instance_id=? and w.status='PENDING_APPROVAL' for update of w
 """,
                        Integer.class,
                        id,
                        event.instanceId());
        if (versions.size() != 1) return;
        var proof = proofs.prove(event);
        if (proof.isEmpty()) return;
        proof.get().verify();
        var now = OffsetDateTime.now(clock);
        int v = versions.getFirst();
        String target =
                switch (event.result()) {
                    case APPROVED -> "PENDING_DISPATCH";
                    case RETURNED, WITHDRAWN -> "DRAFT";
                    case REJECTED -> "REJECTED";
                };
        if (db.update(
                        "update maint.work_order set version=version+1,status=?,updated_at=? where id=? and version=? and status='PENDING_APPROVAL'",
                        target,
                        now,
                        id,
                        v)
                != 1) throw WorkOrderService.stale();
        if (target.equals("DRAFT"))
            db.update(
                    "update maint.work_order set repair_mode=null,need_shutdown=null,est_cost_total=null,submitted_at=null,response_due_at=null,finish_due_at=null where id=?",
                    id);
        var refs =
                Map.of(
                        "completionId",
                        proof.get().completionId(),
                        "instanceId",
                        event.instanceId());
        String action = event.result().name();
        db.update(
                "insert into maint.wo_action(wo_id,version,action,acted_at,from_state,to_state,details) values(?,?,?,?,'PENDING_APPROVAL',?,?::jsonb)",
                id,
                v + 1,
                action,
                now,
                target,
                json.writeValueAsString(refs));
        states.append(
                new StateLogEntry(
                        "WO",
                        id,
                        "PENDING_APPROVAL",
                        target,
                        action,
                        false,
                        true,
                        null,
                        null,
                        null,
                        json.writeValueAsString(refs),
                        now));
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "maint.wo.approval",
                        "maint",
                        "WO",
                        id,
                        null,
                        null,
                        "维修审批结果",
                        refs));
        proof.get().verify();
        origins.changed(id, v + 1, action);
    }
}
