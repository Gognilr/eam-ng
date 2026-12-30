package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;
import static com.plant.eam.project.domain.ProjectRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.ProjectAdmissionApi;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.ProjectTransfer.*;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.moc.api.MocApi;
import com.plant.eam.moc.api.MocApi.CreateMocCmd;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProjectChanges {
    private final JdbcTemplate db;
    private final Ids ids;
    private final ProjectStore s;
    private final NumberingApi numbers;
    private final MocApi moc;
    private final ApprovalCompletionProofApi proofs;
    private final ProjectAdmissionApi admission;

    public ProjectChanges(
            JdbcTemplate db,
            Ids ids,
            ProjectStore s,
            NumberingApi numbers,
            MocApi moc,
            ApprovalCompletionProofApi proofs,
            ProjectAdmissionApi admission) {
        this.db = db;
        this.ids = ids;
        this.s = s;
        this.numbers = numbers;
        this.moc = moc;
        this.proofs = proofs;
        this.admission = admission;
    }

    static Contract contract(ProjectFile f, UUID id) {
        return f.contracts.stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    static Variation change(ProjectFile f, UUID id) {
        return f.changes.stream()
                .filter(c -> c.id().equals(id))
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    void register(ProjectFile f, ProjectCommand c) {
        if (c.target() != null) {
            var old = contract(f, c.target());
            expect(old.company() == null && c.company() != null);
            var actual = admission.company(c.company());
            expect(actual.name().equals(old.winner()));
            f.contracts.set(
                    f.contracts.indexOf(old),
                    new Contract(old.id(), old.number(), old.winner(), actual.id(), old.amount()));
            return;
        }
        String reference = text(c.reference());
        check(
                c.amount() != null
                        && c.amount().signum() >= 0
                        && f.contracts.stream().noneMatch(v -> reference.equals(v.number())));
        String name = c.company() == null ? text(c.note()) : admission.company(c.company()).name();
        f.contracts.add(new Contract(ids.newId(), reference, name, c.company(), c.amount()));
    }

    void draft(ProjectFile f, ProjectCommand c) {
        check(Set.of("DESIGN", "VISA").contains(text(c.kind())) && c.amount() != null);
        boolean visa = "VISA".equals(c.kind());
        if (visa) {
            var company = contract(f, c.target()).company();
            check(
                    c.person() != null
                            && company != null
                            && admission.eligible(c.person(), company, f.location));
        } else check(c.flag() != null);
        UUID id = ids.newId();
        var v =
                new Variation(
                        id,
                        numbers.next("PRJ_CHANGE", Map.of()),
                        c.kind(),
                        text(c.note()),
                        c.amount(),
                        visa ? c.target() : null,
                        visa ? c.person() : null,
                        null,
                        null,
                        f.version + 1,
                        "DRAFT",
                        null,
                        null);
        f.changes.add(v);
        var actor = s.actor().id();
        db.update(
                """
            insert into project.change_order(id,created_at,created_by,updated_at,updated_by,project_id,doc_no,owner_org_id,specialty_code,domain_code,status,payload)
            values(?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
            """,
                id,
                s.now(),
                actor,
                s.now(),
                actor,
                f.id,
                v.no(),
                f.owner,
                f.specialty,
                f.domain,
                v.status(),
                s.encode(v));
    }

    void attachMoc(ProjectFile f) {
        var v = f.changes.getLast();
        var key = moc.createFromSource(new CreateMocCmd("PRJ_CHANGE", v.id(), v.sourceVersion()));
        update(
                f,
                v,
                new Variation(
                        v.id(),
                        v.no(),
                        v.kind(),
                        v.note(),
                        v.amount(),
                        v.contract(),
                        v.person(),
                        null,
                        key,
                        v.sourceVersion(),
                        v.status(),
                        null,
                        null),
                s.actor().id());
    }

    void update(ProjectFile f, Variation old, Variation v, UUID actor) {
        expect(
                db.update(
                                "update project.change_order set updated_at=?,updated_by=?,version=version+1,status=?,approval_id=?,payload=?::jsonb where id=? and project_id=? and payload=?::jsonb",
                                s.now(),
                                actor,
                                v.status(),
                                v.instance(),
                                s.encode(v),
                                old.id(),
                                f.id,
                                s.encode(old))
                        == 1);
        f.changes.set(f.changes.indexOf(old), v);
    }

    void submit(ProjectFile f, UUID id, boolean cancel) {
        var v = change(f, id);
        expect("DRAFT".equals(v.status()));
        UUID instance = null;
        if (!cancel) {
            if (v.kind().equals("VISA"))
                expect(
                        v.signature() != null
                                && admission.eligible(
                                        v.person(),
                                        contract(f, v.contract()).company(),
                                        f.location));
            if (v.moc() != null)
                expect(
                        moc.status(
                                        v.moc(),
                                        new CreateMocCmd("PRJ_CHANGE", id, v.sourceVersion()),
                                        f.equipment != null ? f.equipment : f.location)
                                .permitted());
            instance =
                    s.start(
                            "PRJ_CHANGE",
                            v.id(),
                            v.no(),
                            v.note(),
                            "APPROVAL",
                            "PRJ_CHANGE_FLOW",
                            f.changePin,
                            Map.of(
                                    "change.kind",
                                    v.kind(),
                                    "change.amountDelta",
                                    v.amount(),
                                    "project.type",
                                    f.type,
                                    "managerId",
                                    f.manager.toString()),
                            s.actor().id());
        }
        update(
                f,
                v,
                new Variation(
                        id,
                        v.no(),
                        v.kind(),
                        v.note(),
                        v.amount(),
                        v.contract(),
                        v.person(),
                        v.signature(),
                        v.moc(),
                        v.sourceVersion(),
                        cancel ? "CANCELLED" : "PENDING_APPROVAL",
                        instance,
                        null),
                s.actor().id());
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'PRJ_CHANGE' and #p0.gateCode() == 'APPROVAL'")
    public void result(ApprovalCompleted e) {
        if (!"PRJ_CHANGE".equals(e.docType()) || !"APPROVAL".equals(e.gateCode())) return;
        var f =
                s.raw(
                        db.queryForObject(
                                "select project_id from project.change_order where id=?",
                                UUID.class,
                                e.docId()),
                        true);
        var v = change(f, e.docId());
        if (!"PENDING_APPROVAL".equals(v.status()) || !e.instanceId().equals(v.instance())) return;
        var proof = proofs.prove(e).orElseThrow(ProjectStore::conflict);
        proof.verify();
        var state =
                switch (e.result()) {
                    case APPROVED -> "APPROVED";
                    case REJECTED -> "REJECTED";
                    default -> "DRAFT";
                };
        update(
                f,
                v,
                new Variation(
                        v.id(),
                        v.no(),
                        v.kind(),
                        v.note(),
                        v.amount(),
                        v.contract(),
                        v.person(),
                        v.signature(),
                        v.moc(),
                        v.sourceVersion(),
                        state,
                        e.instanceId(),
                        e.lastOpinion()),
                null);
        s.save(f, "change-result", proof.completionId(), e, null);
        proof.verify();
    }

    Expense expense(ProjectFile f, List<ProjectExecutionApi.Work> orders) {
        var lines = new ArrayList<ProjectLine>();
        for (var x : f.contracts)
            lines.add(new ProjectLine(x.id(), "合同参考", x.number(), null, x.amount(), null));
        for (var x : f.changes)
            if (x.kind().equals("VISA") && x.status().equals("APPROVED"))
                lines.add(
                        new ProjectLine(
                                x.id(), "已批签证", x.no(), null, x.amount(), allocation(f, x.id())));
        for (var w : orders)
            for (var c : w.costs())
                lines.add(
                        new ProjectLine(
                                c.id(),
                                c.category(),
                                w.no(),
                                w.id(),
                                c.amount(),
                                allocation(f, c.id())));
        boolean complete = orders.stream().allMatch(ProjectExecutionApi.Work::costVisible);
        var actual = complete ? total(lines.stream().map(ProjectLine::amount).toList()) : null;
        var trial =
                complete
                        ? total(
                                lines.stream()
                                        .filter(
                                                l ->
                                                        l.allocation() == null
                                                                || !l.allocation().included())
                                        .map(ProjectLine::amount)
                                        .toList())
                        : null;
        return new Expense(f.budget, actual, trial, complete, lines);
    }

    private Allocation allocation(ProjectFile f, UUID id) {
        return f.allocations.stream().filter(a -> a.line().equals(id)).findFirst().orElse(null);
    }

    void allocate(ProjectFile f, ProjectCommand c, Expense expense) {
        var ref = contract(f, c.item());
        expect(
                c.flag() != null
                        && expense.lines().stream()
                                .anyMatch(
                                        l ->
                                                l.id().equals(c.target())
                                                        && (l.order() != null
                                                                || "已批签证".equals(l.kind()))));
        f.allocations.removeIf(a -> a.line().equals(c.target()));
        f.allocations.add(
                new Allocation(c.target(), ref.id(), c.flag(), text(c.note()), s.actor().id()));
    }
}
