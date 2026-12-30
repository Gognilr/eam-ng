package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.moc.api.MocApi.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class SettingActions {
    private final ProfessionalStore s;
    private final ComplianceStore store;
    private final JdbcTemplate db;
    private final MocApi moc;
    private final RuleEngine rules;
    private final ObjectProvider<ApprovalService> approvals;
    private final ApprovalCompletionProofApi proofs;
    private final NumberingApi numbers;
    private final Ids ids;
    private final DataScopeChecker scope;

    public SettingActions(
            ProfessionalStore s,
            ComplianceStore store,
            JdbcTemplate db,
            MocApi moc,
            RuleEngine rules,
            ObjectProvider<ApprovalService> approvals,
            ApprovalCompletionProofApi proofs,
            NumberingApi numbers,
            Ids ids,
            DataScopeChecker scope) {
        this.s = s;
        this.store = store;
        this.db = db;
        this.moc = moc;
        this.rules = rules;
        this.approvals = approvals;
        this.proofs = proofs;
        this.numbers = numbers;
        this.ids = ids;
        this.scope = scope;
    }

    public void apply(SpecFile f, String action, SpecInput c, CurrentUser actor) {
        switch (action) {
            case "request-change" -> {
                require(text(c.setting) && !c.setting.equals(f.setting) && text(c.note));
                scope.requireWrite("INTERLOCK", f.id);
                f.proposed = c.setting;
                f.reason = c.note;
                f.originVersion = f.version;
                db.update(
                        """
                    insert into specialty.setpoint_request(circuit,origin_version,created_at,created_by,old_value,proposed,reason)
                    values(?,?,?,?,?,?,?)
                    """,
                        f.id,
                        f.version,
                        store.now(),
                        actor.id(),
                        f.setting,
                        c.setting,
                        c.note);
                f.moc = moc.createFromSource(new CreateMocCmd("INTERLOCK", f.id, f.version));
                f.pending = true;
                var proof = status(f);
                f.mocNumber = proof.number();
                f.mocVersion = proof.version();
            }
            case "apply-change" -> {
                require(c.mocVersion != null && text(c.note));
                scope.requireWrite("INTERLOCK", f.id);
                var proof = status(f);
                f.mocNumber = approved(f.moc, c.mocVersion, proof);
                expect(
                        Boolean.TRUE.equals(
                                db.queryForObject(
                                        """
                    select exists(select 1 from specialty.setpoint_request
                      where circuit=? and origin_version=? and old_value=? and proposed=? and reason=?)
                    """,
                                        Boolean.class,
                                        f.id,
                                        f.originVersion,
                                        f.setting,
                                        f.proposed,
                                        f.reason)));
                f.mocVersion = proof.version();
                f.setting = f.proposed;
                f.pending = false;
                f.changed = store.now();
                f.proposed = null;
            }
            case "withdraw-change" -> {
                var proof = status(f);
                expect(
                        Set.of("CANCELLED", "REJECTED").contains(proof.state())
                                && !proof.permitted());
                f.pending = false;
                f.proposed = null;
                f.mocVersion = proof.version();
            }
            case "draft" -> {
                require(text(c.setting) && !c.setting.equals(f.setting) && text(c.note));
                f.number = numbers.next("RELAY_SETTING", Map.of());
                f.status = "DRAFT";
                f.approval = null;
                f.applicant = null;
                f.proposed = c.setting;
                f.reason = c.note;
                f.creator = actor.id();
                f.executor = null;
                f.approvalOpinion = null;
            }
            case "submit" -> {
                scope.requireWrite("RELAY_SETTING", f.id);
                String rule = "SPEC_RELAY_FLOW";
                f.rule = rules.pin(List.of(rule)).get(rule);
                expect(f.rule != null);
                var facts = new HashMap<String, Object>();
                facts.put("relay.voltageLevel", f.plan.voltage);
                facts.put("ownerOrgId", f.owner);
                facts.put("equipment.specialtyCode", f.specialty);
                if (f.criticality != null) facts.put("equipment.criticality", f.criticality);
                var flow =
                        rules.evaluateAndLog(rule, f.rule, new Facts(facts), "RELAY_SETTING", f.id)
                                .outputs()
                                .get("flowCode");
                expect(flow instanceof String && text(flow.toString()));
                f.applicant = actor.id();
                f.approval =
                        approvals
                                .getObject()
                                .start(
                                        new StartApproval(
                                                "RELAY_SETTING",
                                                f.id,
                                                f.number,
                                                "继电保护定值 " + f.plan.code,
                                                "APPROVAL",
                                                flow.toString(),
                                                facts,
                                                actor.id()));
                expect(f.approval != null);
                f.status = "PENDING_APPROVAL";
            }
            case "execute" -> {
                require(text(c.note) && f.proposed.equals(c.setting));
                expect(f.approval != null);
                f.executor = actor.id();
                f.status = "EXECUTED";
            }
            case "verify" -> {
                require(text(c.note) && f.proposed.equals(c.setting));
                expect(f.executor != null && !actor.id().equals(f.executor) && f.approval != null);
                f.setting = f.proposed;
                f.proposed = null;
                f.status = "VERIFIED";
                f.changed = store.now();
            }
            default -> throw conflict();
        }
    }

    private MocStatus status(SpecFile f) {
        return moc.status(f.moc, new CreateMocCmd("INTERLOCK", f.id, f.originVersion), f.id);
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'RELAY_SETTING' and #p0.gateCode() == 'APPROVAL'")
    public void decision(ApprovalCompleted event) {
        if (!"RELAY_SETTING".equals(event.docType()) || !"APPROVAL".equals(event.gateCode()))
            return;
        var f = s.raw(event.docId(), true);
        if (!"RELAY".equals(f.plan.kind)
                || !"PENDING_APPROVAL".equals(f.status)
                || f.approval == null
                || !f.approval.equals(event.instanceId())) return;
        var proof = proofs.prove(event).orElseThrow(ComplianceStore::conflict);
        proof.verify();
        f.approvalOpinion = event.lastOpinion();
        f.status = event.result() == ApprovalResult.APPROVED ? "ISSUED" : "REJECTED";
        var input = new SpecInput();
        input.operation = proof.completionId();
        input.version = f.version;
        s.persist(f, "approval", input, ids.newId(), null);
        proof.verify();
    }
}
