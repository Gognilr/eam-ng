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
public class StartupReview {
    private final ProjectStore s;
    private final TurnaroundRecords records;
    private final FieldSigning signing;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final AssetReferenceLockApi assets;
    private final DataScopeChecker scope;
    private final NumberingApi numbers;
    private final ObjectProvider<com.plant.eam.file.api.FileApi> files;
    private final Ids ids;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectProvider<com.plant.eam.project.spi.StartupEvidence> safety;
    private final ProjectExecutionApi work;

    public StartupReview(
            ProjectStore s,
            TurnaroundRecords records,
            FieldSigning signing,
            UserQueryApi users,
            OrgQueryApi org,
            AssetReferenceLockApi assets,
            DataScopeChecker scope,
            NumberingApi numbers,
            ObjectProvider<com.plant.eam.file.api.FileApi> files,
            Ids ids,
            JdbcTemplate db,
            ObjectMapper json,
            ObjectProvider<com.plant.eam.project.spi.StartupEvidence> safety,
            ProjectExecutionApi work) {
        this.s = s;
        this.records = records;
        this.signing = signing;
        this.users = users;
        this.org = org;
        this.assets = assets;
        this.scope = scope;
        this.numbers = numbers;
        this.files = files;
        this.ids = ids;
        this.db = db;
        this.json = json;
        this.safety = safety;
        this.work = work;
    }

    public boolean authorized() {
        return safety.getIfUnique() != null;
    }

    public UUID clearance(ProjectFile f, String purpose, UUID item) {
        expect(authorized());
        return safety.getObject()
                .clearance(f.id, f.version, purpose, item)
                .orElseThrow(ProjectStore::conflict);
    }

    public boolean valid(ProjectFile f, UUID proof, String purpose, UUID item) {
        return proof != null
                && authorized()
                && safety.getObject().valid(f.id, proof, purpose, item);
    }

    public UUID attach(ProjectFile f, UUID file, boolean photo) {
        check(file != null);
        files.getObject().attach(file, DOC, f.id, photo ? "PHOTO" : "PROJECT_DOC");
        return file;
    }

    private UUID user(UUID id) {
        check(id != null && users.user(id).filter(UserRef::active).isPresent());
        return id;
    }

    public ReviewTemplate template(ProjectFile f) {
        var entries =
                db.query(
                        """
            select version,entries from project.pssr_template where type_code=? and location_id is not distinct from cast(? as uuid)
            order by version desc limit 1
            """,
                        (r, n) ->
                                new ReviewTemplate(
                                        f.type,
                                        f.location,
                                        r.getInt(1),
                                        json.readValue(
                                                r.getString(2),
                                                new tools.jackson.core.type.TypeReference<
                                                        Map<String, String>>() {})),
                        f.type,
                        f.location);
        if (!entries.isEmpty()) return entries.getFirst();
        try (var in =
                new org.springframework.core.io.ClassPathResource(
                                "db/seed/default/project/templates.json")
                        .getInputStream()) {
            for (var row : json.readTree(in))
                if (row.path("code").asText().equals(f.settings.pssrTemplate()))
                    return new ReviewTemplate(
                            f.type,
                            f.location,
                            -1,
                            json.convertValue(
                                    row.path("content"),
                                    new tools.jackson.core.type.TypeReference<
                                            Map<String, String>>() {}));
        } catch (java.io.IOException ex) {
            throw conflict();
        }
        return new ReviewTemplate(f.type, f.location, -1, Map.of());
    }

    private void blind(ProjectFile f, Dossier d, String action, Input c) {
        if ("blind-list".equals(action)) {
            check(c.blinds != null && !c.blinds.isEmpty());
            for (var spec : c.blinds) {
                check(spec != null && spec.location() != null);
                scope.requireRead("ASSET_LOCATION", spec.location());
                expect(f.owner.equals(assets.lockLocation(spec.location()).effectiveOwnerOrgId()));
                text(spec.pipe());
                text(spec.specification());
                text(spec.material());
                text(spec.medium());
                text(spec.temperature());
                text(spec.pressure());
                user(spec.installer());
                user(spec.remover());
                String code = text(spec.code());
                expect(d.blinds.stream().noneMatch(v -> code.equals(v.spec.code().strip())));
                var b = new Blind();
                b.spec = spec;
                b.id = ids.newId();
                d.blinds.add(b);
            }
            return;
        }
        var b =
                d.blinds.stream()
                        .filter(v -> v.id.equals(c.target))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        scope.requireRead("ASSET_LOCATION", b.spec.location());
        expect(b.confirmedBy == null);
        if ("blind-confirm".equals(action)) {
            expect(Set.of("REMOVED", "RETAINED").contains(b.state) && !b.history.isEmpty());
            b.confirmedBy = s.actor().id();
            b.basis = text(c.note);
            return;
        }
        var by = s.actor().id();
        expect(
                switch (b.state) {
                    case "WAIT_INSTALL" ->
                            "INSTALLED".equals(c.kind) && by.equals(b.spec.installer());
                    case "INSTALLED" ->
                            ("WAIT_REMOVE".equals(c.kind) || "RETAINED".equals(c.kind))
                                    && by.equals(b.spec.remover());
                    case "WAIT_REMOVE" -> "REMOVED".equals(c.kind) && by.equals(b.spec.remover());
                    default -> false;
                });
        check(
                c.observed != null
                        && !c.observed.isAfter(s.now())
                        && (b.history.isEmpty()
                                || !c.observed.isBefore(b.history.getLast().observed())));
        b.history.add(
                new BlindEntry(
                        c.kind, by, c.observed, s.now(), attach(f, c.file, true), text(c.note)));
        b.state = c.kind;
    }

    public static boolean reset(ProjectFile f, Dossier d) {
        return !f.settings.turnaround()
                || !d.blinds.isEmpty()
                        && d.blinds.stream().allMatch(b -> Overhaul.reset(b.state, b.confirmedBy));
    }

    private void start(ProjectFile f, Dossier d, Input c) {
        expect(
                reset(f, d)
                        && f.settings.needsPssr()
                        && f.items.size() == d.accepted.size()
                        && !f.items.isEmpty());
        var t = template(f);
        expect(
                !t.entries().isEmpty()
                        && c.assignment != null
                        && c.assignment.keySet().equals(t.entries().keySet())
                        && Objects.equals(t.version(), c.sourceVersion));
        d.checks.clear();
        for (var e : t.entries().entrySet())
            d.checks.add(
                    new SafetyCheck(
                            ids.newId(),
                            e.getKey(),
                            e.getValue(),
                            user(c.assignment.get(e.getKey())),
                            null,
                            null,
                            null,
                            null));
        d.reviewVersion = t.version();
        d.reviewNumber = numbers.next("PSSR", Map.of());
        d.pssr = "CHECKING";
        d.approvalProof = null;
        d.clearance = null;
        d.signature = null;
    }

    public static boolean complete(Dossier d) {
        return !d.checks.isEmpty()
                && d.checks.stream()
                        .allMatch(
                                v ->
                                        "PASS".equals(v.result())
                                                || "ISSUE".equals(v.result())
                                                        && d.issues.stream()
                                                                .anyMatch(
                                                                        i ->
                                                                                v.id().equals(
                                                                                                i.check)))
                && Overhaul.cleared(d.issues);
    }

    private Finding find(Dossier d, UUID id) {
        return d.issues.stream()
                .filter(v -> v.id.equals(id))
                .findFirst()
                .orElseThrow(ProjectStore::hidden);
    }

    private void issue(ProjectFile f, Dossier d, Input c, boolean pssr) {
        var v = new Finding();
        v.id = ids.newId();
        v.task = text(c.title);
        v.owner = user(c.person);
        v.due = c.date;
        check(v.due != null);
        v.kind = text(c.kind);
        v.measure = text(c.measure);
        if (pssr) {
            check(Set.of("DESIGN", "QUALITY", "UNFINISHED").contains(v.kind) && c.before != null);
            v.before = c.before;
            v.check = c.target;
            var old =
                    d.checks.stream()
                            .filter(a -> a.id().equals(c.target))
                            .findFirst()
                            .orElseThrow(ProjectStore::hidden);
            expect(old.person().equals(s.actor().id()) && !"PASS".equals(old.result()));
            v.photo = attach(f, c.file, true);
            recordCheck(d, old, c, "ISSUE");
        } else {
            check(Set.of("SAFETY", "QUALITY", "PROGRESS", "RESOURCE").contains(v.kind));
            if (c.file != null) v.photo = attach(f, c.file, true);
        }
        if (c.item != null) v.item = ProjectSources.find(f, c.item).id();
        v.log.add(new FollowUp(s.actor().id(), s.now(), text(c.note)));
        d.issues.add(v);
    }

    private void recordCheck(Dossier d, SafetyCheck old, Input c, String status) {
        check(c.observed != null && !c.observed.isAfter(s.now()));
        d.checks.set(
                d.checks.indexOf(old),
                new SafetyCheck(
                        old.id(),
                        old.category(),
                        old.title(),
                        old.person(),
                        status,
                        text(c.note),
                        c.observed,
                        s.now()));
    }

    public void act(ProjectFile f, Dossier d, String action, Input c, String credential) {
        switch (action) {
            case "blind-list", "blind-update", "blind-confirm" -> blind(f, d, action, c);
            case "resource" -> {
                check(
                        c.cost != null
                                && c.cost.signum() > 0
                                && Set.of("MACHINE", "STAFF", "STOP", "START")
                                        .contains(text(c.kind)));
                if (c.source != null)
                    expect(f.contracts.stream().anyMatch(v -> c.source.equals(v.company())));
                boolean plan = Set.of("STOP", "START").contains(c.kind);
                d.resources.add(
                        new SiteResource(
                                ids.newId(),
                                c.kind,
                                text(c.title),
                                c.cost,
                                c.source,
                                plan || c.file != null ? attach(f, c.file, false) : null,
                                text(c.note)));
            }
            case "meeting" ->
                    d.meetings.add(new FindingsMeeting(s.now(), s.actor().id(), text(c.note)));
            case "issue", "finding" -> issue(f, d, c, "finding".equals(action));
            case "follow", "resolve", "link-order" -> {
                var i = find(d, c.target);
                expect(i.closedBy == null);
                if (i.check != null) s.require("pssr:manage");
                else s.require("project:manage");
                if ("link-order".equals(action)) {
                    expect(
                            i.order == null
                                    && c.order == null
                                    && c.item != null
                                    && (i.item == null || i.item.equals(c.item)));
                    var x = ProjectSources.find(f, c.item);
                    i.item = x.id();
                    i.order = work.corrective(f.id, i.id, x.equipment(), x.location(), i.task);
                }
                if ("resolve".equals(action)) {
                    if (i.order != null) {
                        var bound = work.corrects(f.id, i.id, i.order);
                        var proof = work.proof(i.order);
                        expect(
                                proof != null
                                        && proof.equipment()
                                                .equals(ProjectSources.find(f, i.item).equipment())
                                        && Overhaul.correctiveProof(
                                                i, proof.order(), bound, proof.item())
                                        && !proof.at().isBefore(i.log.getFirst().at()));
                    }
                    i.closedBy = s.actor().id();
                    i.proof = attach(f, c.file, false);
                    i.conclusion = text(c.note);
                }
                i.log.add(new FollowUp(s.actor().id(), s.now(), text(c.note)));
            }
            case "template" -> {
                if (f.location != null) scope.requireWrite("ASSET_LOCATION", f.location);
                var t = template(f);
                check(
                        c.responses != null
                                && !c.responses.isEmpty()
                                && c.responses.keySet().containsAll(t.entries().keySet()));
                c.responses.forEach(
                        (k, v) -> {
                            text(k);
                            text(v);
                        });
                expect(Objects.equals(t.version(), c.sourceVersion));
                db.update(
                        "insert into project.pssr_template(type_code,location_id,version,entries,created_by,created_at) values(?,?,?,?::jsonb,?,?)",
                        f.type,
                        f.location,
                        t.version() + 1,
                        s.encode(c.responses),
                        s.actor().id(),
                        s.now());
            }
            case "start-review" -> start(f, d, c);
            case "check" -> {
                var old =
                        d.checks.stream()
                                .filter(v -> v.id().equals(c.target))
                                .findFirst()
                                .orElseThrow(ProjectStore::hidden);
                expect(old.result() == null && old.person().equals(s.actor().id()));
                recordCheck(d, old, c, "PASS");
            }
            case "decline" -> {
                d.pssr = "NOT_APPROVED";
                d.opinion = text(c.note);
            }
            case "conclude" -> {
                expect(reset(f, d) && complete(d) && "CHECKING".equals(d.pssr));
                d.clearance = clearance(f, "PSSR", null);
                d.opinion = text(c.note);
                d.signature = signing.signReview(f, "PSSR_SIGN", d, credential);
                d.pssr = "CONCLUDING";
                records.start(
                        f,
                        d,
                        "PSSR",
                        "开车前审查 · " + d.reviewNumber,
                        Map.of(
                                "gate",
                                "PSSR",
                                "project.type",
                                f.type,
                                "project.ownerOrgId",
                                f.owner,
                                "ownerOrgId",
                                f.owner,
                                "project.estInvestment",
                                f.estimate));
            }
            default -> throw denied();
        }
    }
}
