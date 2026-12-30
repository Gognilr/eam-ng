package com.plant.eam.project.app;

import static com.plant.eam.project.app.ProjectStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.ProjectExecutionApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.project.api.*;
import com.plant.eam.project.api.ProjectModel.*;
import com.plant.eam.project.api.Turnaround.*;
import com.plant.eam.project.domain.Overhaul;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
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
public class TurnaroundRecords implements com.plant.eam.project.spi.HandoverProof {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<com.plant.eam.project.spi.StartupEvidence> safety;

    private final ProjectStore s;
    private final DataScopeChecker scope;
    private final ProjectReadiness site;
    private final ProjectExecutionApi work;
    private final ProfessionalEvidenceApi professional;
    private final EquipmentInspectionApi inspection;
    private final ApprovalCompletionProofApi proofs;
    private final Ids ids;

    public TurnaroundRecords(
            JdbcTemplate db,
            ObjectMapper json,
            ProjectStore s,
            DataScopeChecker scope,
            ProjectReadiness site,
            ProjectExecutionApi work,
            ProfessionalEvidenceApi professional,
            EquipmentInspectionApi inspection,
            ApprovalCompletionProofApi proofs,
            Ids ids) {
        this.db = db;
        this.json = json;
        this.s = s;
        this.scope = scope;
        this.site = site;
        this.work = work;
        this.professional = professional;
        this.inspection = inspection;
        this.proofs = proofs;
        this.ids = ids;
    }

    public Dossier read(UUID project) {
        return db
                .query(
                        "select payload from project.turnaround where project_id=? order by version desc limit 1",
                        (r, n) -> json.readValue(r.getString(1), Dossier.class),
                        project)
                .stream()
                .findFirst()
                .orElseGet(Dossier::new);
    }

    public Dossier visible(ProjectFile f) {
        var d = read(f.id);
        if (!site.visible(f)) throw hidden();
        for (var l : d.pool) {
            if (!s.hasExternal("asset:equipment:view")
                    || !scope.canRead("EQUIPMENT", l.equipment)
                    || !s.hasExternal("asset:location:view")
                    || !scope.canRead("ASSET_LOCATION", l.location)) throw hidden();
            if ("BACKLOG".equals(l.kind)
                    && (!s.hasExternal("pm:backlog:view")
                            || !scope.canRead("PM_BACKLOG", l.source))) throw hidden();
            if ("REFORM".equals(l.kind) && !scope.canRead(DOC, l.source)) throw hidden();
            if ("INSPECTION".equals(l.kind)
                    && !l.equipment.equals(professional.inspection(l.source).equipment()))
                throw hidden();
        }
        for (var b : d.blinds) scope.requireRead("ASSET_LOCATION", b.spec.location());
        for (var v : d.assets) {
            scope.requireRead("ASSET_LOCATION", v.input.getLocationId());
            if (v.equipment != null) scope.requireRead("EQUIPMENT", v.equipment);
        }
        for (var id : d.retired.values()) scope.requireRead("EQUIP_CHANGE", id);
        for (var doc : d.documents) scope.requireRead("EQUIPMENT", doc.equipment());
        for (var map : d.evidence.values())
            for (var r : map.values()) {
                if (!r.revision()
                        .equals(
                                professional
                                        .original(r.equipment(), r.id(), r.version())
                                        .revision())) throw hidden();
            }
        for (var issue : d.issues) if (issue.order != null) scope.requireRead("WO", issue.order);
        return d;
    }

    public void persist(
            ProjectFile f, Dossier d, String action, UUID op, Object c, CurrentUser actor) {
        var id = s.save(f, "ta-" + action, op, c, actor);
        db.update(
                "insert into project.turnaround(id,project_id,version,created_at,created_by,payload) values(?,?,?,?,?,?::jsonb)",
                id,
                f.id,
                f.version,
                s.now(),
                actor == null ? null : actor.id(),
                s.encode(d));
    }

    public boolean prepared(ProjectFile f) {
        var d = visible(f);
        return d.frozen
                && d.baseline > 0
                && d.approval == null
                && d.pool.stream()
                        .noneMatch(
                                v ->
                                        Set.of("SUBMITTED", "REVIEWED", "APPROVED")
                                                .contains(v.status));
    }

    public Map<UUID, List<ProjectExecutionApi.Control>> controls(ProjectFile f) {
        var result = new LinkedHashMap<UUID, List<ProjectExecutionApi.Control>>();
        for (var x : f.items)
            if (x.order() != null) result.put(x.order(), work.controls(x.order()));
        return result;
    }

    public boolean readyForAcceptance(ProjectFile f) {
        if (f.items.isEmpty() || f.settings.turnaround() && !prepared(f)) return false;
        var d = visible(f);
        if (f.settings.turnaround() && d.tasks.size() != f.items.size()) return false;
        for (var x : f.items) {
            if (x.completion() == null || x.order() == null) return false;
            var p = work.proof(x.order());
            if (p == null
                    || !x.order().equals(p.order())
                    || !x.completion().equals(p.completion())
                    || !f.id.equals(p.project())
                    || !x.id().equals(p.item())
                    || !x.equipment().equals(p.equipment())
                    || !x.completedAt().isEqual(p.at())) return false;
            for (var point : work.controls(x.order()))
                if ("H".equals(point.kind())
                        && (!"PASSED".equals(point.result()) || point.proof() == null))
                    return false;
        }
        return true;
    }

    public boolean verified(UUID project, UUID item, UUID order, UUID completion) {
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
            select exists(select 1 from project.handover h join project.turnaround t
            on t.project_id=h.project_id and t.version=h.version
            join project.assignment a on a.project_id=h.project_id and a.subitem_id=h.subitem_id
            where h.project_id=? and h.subitem_id=? and h.order_id=? and h.completion_id=?
              and a.order_id=h.order_id and a.completion_id=h.completion_id and a.released_at is null
              and t.payload->>'archived'='true' and t.payload->'handover'->>'original' is not null)
            """,
                        Boolean.class,
                        project,
                        item,
                        order,
                        completion));
    }

    public void receipt(ProjectFile f, Subitem x) {
        db.update(
                """
            insert into project.handover(project_id,subitem_id,order_id,completion_id,version,created_at,created_by)
            values(?,?,?,?,?,?,?)
            """,
                f.id,
                x.id(),
                x.order(),
                x.completion(),
                f.version,
                s.now(),
                s.actor().id());
        expect(verified(f.id, x.id(), x.order(), x.completion()));
    }

    public void start(
            ProjectFile f, Dossier d, String gate, String title, Map<String, Object> facts) {
        boolean pssr = "PSSR".equals(gate);
        expect(f.approval == null && d.approval == null);
        d.gate = gate;
        d.approval =
                s.start(
                        DOC,
                        f.id,
                        f.number,
                        title,
                        gate,
                        pssr ? "PRJ_FLOW" : "PRJ_SCOPE_CHANGE_FLOW",
                        pssr ? f.flowPin : d.scopePin,
                        facts,
                        s.actor().id());
        f.approval = d.approval;
        f.approvalGate = gate;
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'PROJECT' and {'PSSR','SCOPE'}.contains(#p0.gateCode())")
    public void decided(ApprovalCompleted e) {
        if (!DOC.equals(e.docType())
                || !("PSSR".equals(e.gateCode()) || "SCOPE".equals(e.gateCode()))) return;
        var f = s.raw(e.docId(), true);
        var d = read(f.id);
        if (d.approval == null
                || !d.approval.equals(e.instanceId())
                || !d.approval.equals(f.approval)
                || !d.gate.equals(e.gateCode())) return;
        var p = proofs.prove(e).orElseThrow(ProjectStore::conflict);
        p.verify();
        boolean ok = e.result() == ApprovalResult.APPROVED;
        d.opinion = e.lastOpinion();
        if ("PSSR".equals(d.gate)) {
            if (ok)
                expect(
                        safety.getIfUnique() != null
                                && safety.getObject().valid(f.id, d.clearance, "PSSR", null));
            expect(
                    "CONCLUDING".equals(d.pssr)
                            && d.signature != null
                            && d.clearance != null
                            && Overhaul.cleared(d.issues));
            d.pssr = ok ? "APPROVED" : "NOT_APPROVED";
            d.approvalProof = ok ? p.completionId() : null;
        } else {
            var old = d.decisions.getLast();
            expect(d.approval.equals(old.approval()));
            var l =
                    d.pool.stream()
                            .filter(v -> v.id.equals(old.line()))
                            .findFirst()
                            .orElseThrow(ProjectStore::conflict);
            l.status = ok ? "APPROVED" : "ADD".equals(old.action()) ? "REVIEWED" : "INCLUDED";
            d.decisions.set(
                    d.decisions.size() - 1,
                    new ScopeDecision(
                            l.id,
                            old.action(),
                            d.approval,
                            old.reason(),
                            ok ? "APPROVED" : "REJECTED",
                            s.now()));
        }
        f.approval = null;
        f.approvalGate = null;
        d.approval = null;
        persist(f, d, "decision", p.completionId(), e, null);
        if ("PSSR".equals(d.gate) && ok) s.notice(f, "project.pssr.approved");
        p.verify();
    }

    public boolean reportable(UUID order) {
        return "IN_PROGRESS".equals(work.read(order).state());
    }
}
