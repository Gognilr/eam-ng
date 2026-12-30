package com.plant.eam.permit.app;

import static com.plant.eam.permit.app.PermitStore.*;
import static com.plant.eam.permit.domain.PermitHistory.*;
import static com.plant.eam.permit.domain.PermitRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.feature.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.maint.api.WorkSiteApi.WorkSite;
import com.plant.eam.maint.spi.WorkEvidence;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.EnergyApi.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class WorkPermitGate
        implements com.plant.eam.maint.spi.WorkFactSource,
                com.plant.eam.specialty.spi.RecoveryGate {
    private final PermitStore s;
    private final WorkSiteApi orders;
    private final EnergyApi energy;
    private final PermitChecks checks;
    private final PermitSigning signing;
    private final DataScopeChecker scope;
    private final PermissionApi rights;

    public WorkPermitGate(
            PermitStore s,
            WorkSiteApi orders,
            EnergyApi energy,
            PermitChecks checks,
            PermitSigning signing,
            DataScopeChecker scope,
            PermissionApi rights) {
        this.s = s;
        this.orders = orders;
        this.energy = energy;
        this.checks = checks;
        this.signing = signing;
        this.scope = scope;
        this.rights = rights;
    }

    public Set<Kind> supports() {
        return Set.of(Kind.START_GATE, Kind.RESUME_GATE, Kind.COMPLETE_GATE);
    }

    private boolean valid(PermitFile f, WorkSite w, boolean enabled, boolean resume) {
        if (f.frozen
                || f.shiftEnd == null
                || f.started == null
                || !s.now().isBefore(f.deadline)
                || !current(f.started, s.now(), f.shiftEnd)
                || !covers(f.parts, w.required(), f.status, true)) return false;
        if (w.interrupted() != null
                && (!f.started.isAfter(w.interrupted())
                        || resume
                                && "INTERNAL".equals(f.plan.mode())
                                && last(f, "resume", null) == null
                                && f.created.isBefore(w.interrupted()))) return false;
        if ("INTERNAL".equals(f.plan.mode())) {
            if (!modeAllowed(enabled, f.plan.mode(), guarded(f, s.now()), !f.frozen)
                    || overdue(f, s.now())
                    || !briefed(members(f), signed(f), liveShift(f, s.now()))) return false;
            checks.ready(f, w, false);
            return checks.proof(f, f.id, "SHIFT").facts().path("confirmed").asBoolean(false);
        }
        var exempt = "EXEMPT".equals(f.plan.mode());
        if (!exempt && enabled || exempt && !w.required().isEmpty()) return false;
        checks.scope(f, w);
        var basis = checks.proof(f, f.id, exempt ? "EXEMPTION" : "ORIGINAL").facts();
        return basis.path("verified").asBoolean(false)
                && basis.path("shift").asBoolean(false)
                && w.location().toString().equals(basis.path("location").asText())
                && f.plan.external().equals(basis.path("number").asText())
                && w.order().toString().equals(basis.path("order").asText())
                && (exempt
                        ? basis.path("lowRisk").asBoolean(false)
                                && basis.path("listed").asBoolean(false)
                        : basis.path("issued").asBoolean(false)
                                && basis.path("isolated").asBoolean(false));
    }

    public Optional<Fact> read(Kind kind, WorkEvidence.Check check) {
        try {
            return evaluate(kind, check);
        } catch (BizException error) {
            if (!"PERMIT-001".equals(error.code())) throw error;
            return Optional.empty();
        }
    }

    private Optional<Fact> evaluate(Kind kind, WorkEvidence.Check check) {
        if (!supports().contains(kind)) return Optional.empty();
        var u = s.actor();
        if (!u.id().equals(check.actor())
                || !rights.has(u.id(), "maint:wo:execute")
                || !rights.has(u.id(), "maint:wo:view")
                || !scope.canRead("WO", check.order())
                || !s.hasRight(u, "permit:view")) return Optional.empty();
        boolean complete = kind == Kind.COMPLETE_GATE;
        boolean resume = kind == Kind.RESUME_GATE;
        if (!(complete ? "complete" : resume ? "resume" : "start").equals(check.action())
                || check.command() != null
                        && check.command().path("version").asInt(-1) != check.version())
            return Optional.empty();
        var enabled = s.enabled();
        var w = orders.lock(check.order());
        if (!w.equipment().equals(check.equipment())
                || w.version() != check.version()
                || !u.id().equals(w.executor())
                || !(complete ? "IN_PROGRESS" : resume ? "SUSPENDED" : "PREPARING")
                        .equals(w.status())) return Optional.empty();
        energy.serialize();
        var all = s.byOrder(w.order());
        if (all.isEmpty()) return Optional.empty();
        PermitFile original = null;
        Instant end = Instant.MAX;
        for (var f : all) {
            if (!signing.canRead(u.id(), f.id)
                    || !f.equipment.equals(w.equipment())
                    || !f.installation.equals(w.installation())
                    || f.frozen
                    || f.history.stream()
                            .anyMatch(
                                    l ->
                                            l.signature() != null
                                                    && !signing.verified(
                                                            l.signature(), l.actor(), l.field())))
                return Optional.empty();
            if (FINISHED.contains(f.status)) {
                if (!freed(f)
                        || checks.links(f, false).stream()
                                .anyMatch(d -> !"CLOSED".equals(d.state())))
                    return Optional.empty();
                if (complete
                        && "CLOSED".equals(f.status)
                        && f.closed != null
                        && (w.rework() == null
                                || f.started != null && f.started.isAfter(w.rework()))) {
                    var facts =
                            checks.proof(
                                            f,
                                            f.id,
                                            "INTERNAL".equals(f.plan.mode())
                                                    ? "COMPLETION"
                                                    : "FINISH")
                                    .facts();
                    if ("INTERNAL".equals(f.plan.mode())) {
                        if (!facts.path("completed").asBoolean(false)) return Optional.empty();
                    } else if (!facts.path("complete").asBoolean(false)
                            || !facts.path("closed").asBoolean(false)
                            || !facts.path("released").asBoolean(false)
                            || !facts.path("verified").asBoolean(false)
                            || !w.location().toString().equals(facts.path("location").asText())
                            || !w.order().toString().equals(facts.path("order").asText())
                            || !f.plan.external().equals(facts.path("number").asText()))
                        return Optional.empty();
                    original = f;
                }
                continue;
            }
            if (complete || !valid(f, w, enabled, resume)) return Optional.empty();
            original = f;
            end = earlier(end, earlier(f.deadline, f.shiftEnd));
        }
        if (original == null || !s.now().isBefore(end)) return Optional.empty();
        if (complete) {
            var contacts = energy.forOrder(w.order());
            if (contacts.stream().anyMatch(doc -> !"CLOSED".equals(doc.status)))
                return Optional.empty();
        }
        if (!complete
                && all.stream()
                        .anyMatch(
                                v ->
                                        "ACTIVE".equals(v.status)
                                                && !v.plan.mode()
                                                        .equals(enabled ? "INTERNAL" : "EXTERNAL")
                                                && !"EXEMPT".equals(v.plan.mode())))
            return Optional.empty();
        return Optional.of(
                new Fact(
                        kind,
                        check,
                        new WorkEvidence.Reference(original.id, original.created, end),
                        new Confirmed()));
    }

    public boolean released(EnergyFile contact, boolean actual) {
        var all = s.contact(contact);
        if (all.stream().noneMatch(v -> v.plan.documents().contains(contact.id))) {
            var external = checks.externalRecovery(contact, actual);
            if (!external) return false;
        }
        return all.stream()
                .allMatch(v -> authorized(v) && (!actual || actual(v) && locks(v).isEmpty()));
    }
}
