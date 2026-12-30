package com.plant.eam.contractor.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "仅消费匹配单位版本和审批实例的真实回执")
public class AdmissionCompletion {
    private final JdbcTemplate db;
    private final ContractorAccess gate;
    private final QualificationLedger ledger;
    private final AuditApi audit;
    private final ApprovalCompletionProofApi proofs;
    private final NotifyApi notify;

    public AdmissionCompletion(
            JdbcTemplate db,
            ContractorAccess gate,
            QualificationLedger ledger,
            AuditApi audit,
            ApprovalCompletionProofApi proofs,
            NotifyApi notify) {
        this.db = db;
        this.gate = gate;
        this.ledger = ledger;
        this.audit = audit;
        this.proofs = proofs;
        this.notify = notify;
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'CONTRACTOR_ADMISSION' and #p0.gateCode() == 'APPROVAL'")
    public void complete(ApprovalCompleted event) {
        if (!"CONTRACTOR_ADMISSION".equals(event.docType())
                || !"APPROVAL".equals(event.gateCode())
                || event.result() == null) return;
        var rows =
                db.queryForList(
                        """
            select a.company_id,a.valid_months,a.created_by,a.company_version,c.version from contractor.company_admission a
            join contractor.company c on c.id=a.company_id where a.id=? and a.instance_id=? and a.status='REVIEWING'
            for update of c,a
            """,
                        event.docId(),
                        event.instanceId());
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        var proof = proofs.prove(event).orElseThrow(ContractorAccess::conflict);
        proof.verify();
        UUID id = (UUID) row.get("company_id");
        boolean approved = event.result() == ApprovalResult.APPROVED;
        boolean effective =
                approved
                        && Objects.equals(row.get("company_version"), row.get("version"))
                        && !ledger.expired(id)
                        && !ledger.listed(id, null)
                        && ((Integer) row.get("valid_months")) > 0;
        LocalDate until =
                effective
                        ? gate.day().plusMonths((Integer) row.get("valid_months")).minusDays(1)
                        : null;
        if (effective)
            db.update(
                    "update contractor.company set admitted_until=?,suspended=false,updated_at=?,version=version+1 where id=?",
                    until,
                    gate.now(),
                    id);
        db.update(
                "update contractor.company_admission set status=?,completion_id=?,valid_to=?,updated_at=?,version=version+1 where id=?",
                approved && !effective ? "STALE" : event.result().name(),
                proof.completionId(),
                until,
                gate.now(),
                event.docId());
        notify.publish(
                new NotifyCommand(
                        (UUID) row.get("created_by"),
                        "contractor.admission.result",
                        "RESULT",
                        "准入审核已结束",
                        "请复核审核回执和当前资格。",
                        "CONTRACTOR_ADMISSION",
                        event.docId()));
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "contractor.admission.completed",
                        "contractor",
                        "CONTRACTOR_ADMISSION",
                        event.docId(),
                        null,
                        null,
                        "准入审核回执",
                        Map.of("effective", effective, "instance", event.instanceId())));
        proof.verify();
    }
}
