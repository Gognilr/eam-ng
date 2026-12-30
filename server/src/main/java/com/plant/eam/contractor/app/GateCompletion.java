package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class GateCompletion {
    private final JdbcTemplate db;
    private final GateAccess guard;
    private final ContractorAccess access;
    private final ApprovalCompletionProofApi proofs;
    private final EntryDesk entries;
    private final AccessLedger grants;

    public GateCompletion(
            JdbcTemplate db,
            GateAccess guard,
            ContractorAccess access,
            ApprovalCompletionProofApi proofs,
            EntryDesk entries,
            AccessLedger grants) {
        this.db = db;
        this.guard = guard;
        this.access = access;
        this.proofs = proofs;
        this.entries = entries;
        this.grants = grants;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "{'ENTRY_PERMIT','MATERIAL_PASS'}.contains(#p0.docType())")
    public void complete(ApprovalCompleted event) {
        if (!Set.of(GateAccess.ENTRY, GateAccess.MATERIAL).contains(event.docType())
                || event.result() == null) return;
        var id = event.docId();
        var type = event.docType();
        var doc = guard.row(type, id, true);
        var stages =
                db.queryForList(
                        """
            select stage from contractor.entry_review where doc_type=? and doc_id=? and instance_id=?
                and stage=? and result is null for update
            """,
                        String.class,
                        type,
                        id,
                        event.instanceId(),
                        event.gateCode());
        if (stages.isEmpty()) return;
        var proof = proofs.prove(event).orElseThrow(ContractorAccess::conflict);
        proof.verify();
        boolean approved = event.result() == ApprovalResult.APPROVED;
        var status = (String) doc.get("status");
        var stage = stages.getFirst();
        var rejected = event.result() == ApprovalResult.REJECTED ? "REJECTED" : "DRAFT";
        db.update(
                """
            update contractor.entry_review set completion_id=?,result=?,version=version+1,updated_at=? where instance_id=?
            """,
                proof.completionId(),
                event.result().name(),
                access.now(),
                event.instanceId());
        if (type.equals(GateAccess.MATERIAL)) {
            if ("REVIEWING".equals(status))
                db.update(
                        "update contractor.material_pass set status=?,version=version+1,updated_at=? where id=?",
                        approved ? "APPROVED" : rejected,
                        access.now(),
                        id);
            if (!approved && "REJECTED".equals(rejected) && doc.get("wo_id") != null)
                events.publishEvent(new MaterialPassApi.Stopped(id, rejected));
        } else if (stage.equals("EXTEND")) {
            var until = GateAccess.date(doc, "extension");
            boolean valid =
                    approved
                            && until != null
                            && status.equals("ACTIVE")
                            && !access.day().isAfter(GateAccess.date(doc, "valid_to"))
                            && entries.original(doc).input().persons().stream()
                                    .allMatch(p -> entries.eligible(doc, p.personId()));
            db.update(
                    """
                update contractor.entry_permit set extension=null,valid_to=case when ? then extension else valid_to end,
                version=version+1,updated_at=? where id=?
                """,
                    valid,
                    access.now(),
                    id);
            if (valid)
                for (var pass :
                        db.queryForList(
                                """
                update contractor.pass set valid_to=?,version=version+1,updated_at=? where entry_id=? and status='VALID' returning id
                """,
                                UUID.class,
                                until,
                                access.now(),
                                id)) grants.sync(pass);
        } else if (!"CANCELLED".equals(status)) {
            var next =
                    switch (stage) {
                        case "APPROVAL" ->
                                "REVIEWING".equals(status)
                                        ? ((boolean) doc.get("leader_required")
                                                ? "LEADER"
                                                : "TRAINING")
                                        : null;
                        case "LEADER" -> "LEADER_REVIEW".equals(status) ? "TRAINING" : null;
                        case "SECURITY" -> "SECURITY_REVIEW".equals(status) ? "ISSUING" : null;
                        default -> null;
                    };
            if (next == null) throw conflict();
            entries.status(id, approved ? next : rejected, null);
            if (approved && "ISSUING".equals(next))
                guard.notifyDuty("pass:issue", "entry.issuing-needed", id, "入厂综治审批完成，待制证");
            if (approved && "TRAINING".equals(next)) {
                entries.advance(id);
                if ("TRAINING".equals(guard.row(type, id, false).get("status")))
                    guard.alert(
                            "entry.training-needed",
                            type,
                            id,
                            (UUID) doc.get("created_by"),
                            "审批通过，尚有人员需完成培训");
            }
        }
        guard.audit("review.completed", type, id);
        proof.verify();
    }
}
