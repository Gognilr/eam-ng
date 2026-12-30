package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class ReviewGate {
    private final PmStore s;
    private final JdbcTemplate db;
    private final RuleEngine rules;
    private final ApprovalService approval;
    private final ApprovalCompletionProofApi proofs;
    private final ObjectProvider<Procedures> procedures;
    private final ObjectProvider<Plans> plans;
    private final ObjectProvider<Deferrals> deferrals;

    public ReviewGate(
            PmStore s,
            JdbcTemplate db,
            RuleEngine rules,
            ApprovalService approval,
            ApprovalCompletionProofApi proofs,
            ObjectProvider<Procedures> procedures,
            ObjectProvider<Plans> plans,
            ObjectProvider<Deferrals> deferrals) {
        this.s = s;
        this.db = db;
        this.rules = rules;
        this.approval = approval;
        this.proofs = proofs;
        this.procedures = procedures;
        this.plans = plans;
        this.deferrals = deferrals;
    }

    public Row submit(Row row, String rule, Map<String, Object> facts) {
        s.guard(row, true);
        expect(row.is("DRAFT"));
        var type = doc(row.kind());
        var version = rules.pin(List.of(rule)).get(rule);
        expect(version != null);
        var result =
                rules.evaluateAndLog(rule, version, new Facts(facts), type, row.id())
                        .outputs()
                        .get("flowCode");
        if (!(result instanceof String flow) || flow.isBlank()) throw conflict();
        var context = new HashMap<>(facts);
        context.put("ownerOrgId", row.owner().org());
        var who = s.actor();
        var instance =
                approval.start(
                        new StartApproval(
                                type,
                                row.id(),
                                row.id().toString(),
                                row.title(),
                                "APPROVAL",
                                flow,
                                context,
                                who));
        var sent = s.state(row, "PENDING_APPROVAL", who);
        db.update(
                """
            insert into pm.review(instance_id,kind,subject,submitted_version,rule_id,created_at,created_by)
            values(?,?,?,?,?,?,?)
            """,
                instance,
                row.kind(),
                row.id(),
                sent.version(),
                version,
                s.now(),
                who);
        return sent;
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "{'PROC','MAINT_PLAN','PLAN_CHANGE','PM_DEFERRAL'}.contains(#p0.docType()) and #p0.gateCode() == 'APPROVAL'")
    public void complete(ApprovalCompleted e) {
        if (!Set.of("PROC", "MAINT_PLAN", "PLAN_CHANGE", "PM_DEFERRAL").contains(e.docType())
                || !"APPROVAL".equals(e.gateCode())
                || e.result() == null) return;
        var pending =
                db.query(
                        """
            select d.* from pm.entry d join pm.review r on r.subject=d.id and r.kind=d.kind and r.submitted_version=d.version
            where d.status='PENDING_APPROVAL' and r.result is null and r.instance_id=? and d.id=? for update of d,r
            """,
                        MAPPER,
                        e.instanceId(),
                        e.docId());
        if (pending.isEmpty()) return;
        var row = pending.getFirst();
        expect(doc(row.kind()).equals(e.docType()));
        var proof = proofs.prove(e).orElseThrow(PmStore::conflict);
        proof.verify();
        boolean ok = e.result() == ApprovalResult.APPROVED;
        if (!ok) {
            s.state(
                    row,
                    Set.of("PROC", "PLAN").contains(row.kind())
                            ? "DRAFT"
                            : e.result() == ApprovalResult.WITHDRAWN ? "CANCELLED" : "REJECTED",
                    null);
            if ("PM_DEFERRAL".equals(row.kind()))
                deferrals.getObject().resolve(row, false, e.instanceId());
        } else
            switch (row.kind()) {
                case "PROC" -> procedures.getObject().activate(s.state(row, "SCHEDULED", null));
                case "PLAN" -> plans.getObject().release(row);
                case "PLAN_CHANGE" -> plans.getObject().apply(row);
                case "PM_DEFERRAL" -> deferrals.getObject().resolve(row, true, e.instanceId());
                default -> throw conflict();
            }
        db.update(
                "update pm.review set completion_id=?,result=? where instance_id=?",
                proof.completionId(),
                e.result().name(),
                e.instanceId());
        proof.verify();
    }
}
