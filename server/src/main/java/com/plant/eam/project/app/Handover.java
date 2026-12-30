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
import com.plant.eam.moc.api.MocApi;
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
public class Handover implements com.plant.eam.asset.spi.EquipmentBusinessSourceProvider {
    private final ProjectStore s;
    private final TurnaroundRecords records;
    private final StartupReview review;
    private final FieldSigning signing;
    private final ProjectReadiness site;
    private final EquipmentHandoverApi ledger;
    private final EquipmentChangeQueryApi changes;
    private final EquipmentApi equipment;
    private final AssetReferenceLockApi assets;
    private final EquipmentOccurrenceApi occurrences;
    private final ProjectExecutionApi work;
    private final ProfessionalEvidenceApi professional;
    private final EquipmentInspectionApi inspection;
    private final OrgQueryApi org;
    private final DataScopeChecker scope;
    private final ProjectOriginalApi originals;
    private final MocApi moc;
    private final Ids ids;
    private final ObjectProvider<com.plant.eam.file.api.FileApi> files;
    private final ObjectProvider<com.plant.eam.file.api.FileBusinessReferenceApi> attachments;
    private final ObjectProvider<SignatureApi> signatures;
    private final jakarta.validation.Validator validator;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ObjectProvider<EquipmentBusinessWriteApi> history;

    public Handover(
            ProjectStore s,
            TurnaroundRecords records,
            StartupReview review,
            FieldSigning signing,
            ProjectReadiness site,
            EquipmentHandoverApi ledger,
            EquipmentChangeQueryApi changes,
            EquipmentApi equipment,
            AssetReferenceLockApi assets,
            EquipmentOccurrenceApi occurrences,
            ProjectExecutionApi work,
            ProfessionalEvidenceApi professional,
            EquipmentInspectionApi inspection,
            OrgQueryApi org,
            DataScopeChecker scope,
            ProjectOriginalApi originals,
            MocApi moc,
            Ids ids,
            ObjectProvider<com.plant.eam.file.api.FileApi> files,
            ObjectProvider<com.plant.eam.file.api.FileBusinessReferenceApi> attachments,
            ObjectProvider<SignatureApi> signatures,
            jakarta.validation.Validator validator,
            JdbcTemplate db,
            ObjectMapper json,
            ObjectProvider<EquipmentBusinessWriteApi> history) {
        this.s = s;
        this.records = records;
        this.review = review;
        this.signing = signing;
        this.site = site;
        this.ledger = ledger;
        this.changes = changes;
        this.equipment = equipment;
        this.assets = assets;
        this.occurrences = occurrences;
        this.work = work;
        this.professional = professional;
        this.inspection = inspection;
        this.org = org;
        this.scope = scope;
        this.originals = originals;
        this.moc = moc;
        this.ids = ids;
        this.files = files;
        this.attachments = attachments;
        this.signatures = signatures;
        this.validator = validator;
        this.db = db;
        this.json = json;
        this.history = history;
    }

    public static void create(EquipmentHandoverApi ledger, UUID project, NewAsset row) {
        expect(row.confirmedBy != null && row.equipment == null && row.input != null);
        var created = ledger.createFromHandover(project, row.input);
        row.code = created.equipCode();
        row.equipment = created.equipmentId();
    }

    public static void retire(
            EquipmentHandoverApi ledger, ProjectFile f, Dossier d, UUID old, String note) {
        expect("RENEWAL".equals(f.type) && old != null && !d.retired.containsKey(old));
        if (!old.equals(f.equipment) && f.items.stream().noneMatch(x -> old.equals(x.equipment())))
            throw hidden();
        d.retired.put(old, ledger.requestScrap(f.id, old, text(note)));
    }

    private void asset(ProjectFile f, Dossier d, String action, Input c, String credential) {
        if ("retire".equals(action)) {
            retire(ledger, f, d, c.equipment, c.reason);
            return;
        }
        if ("new-asset".equals(action)) {
            check(
                    c.asset != null
                            && c.asset.getLocationId() != null
                            && validator.validate(c.asset).isEmpty());
            scope.requireRead("ASSET_LOCATION", c.asset.getLocationId());
            expect(
                    f.owner.equals(
                            assets.lockLocation(c.asset.getLocationId()).effectiveOwnerOrgId()));
            expect(
                    d.assets.stream()
                            .noneMatch(
                                    v -> v.input.getLocationId().equals(c.asset.getLocationId())));
            var row = new NewAsset();
            row.id = ids.newId();
            row.author = s.actor().id();
            row.input = c.asset;
            d.assets.add(row);
            return;
        }
        var row =
                d.assets.stream()
                        .filter(v -> v.id.equals(c.target))
                        .findFirst()
                        .orElseThrow(ProjectStore::hidden);
        expect(row.equipment == null);
        if ("confirm-asset".equals(action)) {
            if (!org.hasTag(s.actor().orgUnitId(), "EQUIP_MGMT")) throw denied();
            expect(row.confirmedBy == null);
            row.signature = signing.signReview(f, "PRJ_HANDOVER", row, credential);
            row.confirmedBy = s.actor().id();
            return;
        }
        expect(
                row.confirmedBy != null
                        && row.signature != null
                        && signatures.getObject().verify(row.signature).valid());
        if ("submit-asset".equals(action)) {
            row.review = ledger.submitReview(f.id, row.input);
            row.applicant = s.actor().id();
        } else {
            expect(row.review != null && s.actor().id().equals(row.applicant));
            create(ledger, f.id, row);
            var e = equipment.get(row.equipment);
            expect(
                    row.code.equals(e.equipCode())
                            && row.input.getLocationId().equals(e.locationId())
                            && f.owner.equals(e.ownerOrgId()));
            s.notice(f, "project.equipment.handed-over");
        }
    }

    private void validateInspection(Subitem x) {
        var basis = inspection.basis(x.equipment());
        expect(
                x.equipment().equals(basis.equipment())
                        && !basis.blocked()
                        && basis.outstanding().isEmpty()
                        && (basis.due() == null || !basis.due().isBefore(s.today())));
    }

    private ProfessionalEvidenceApi.Conclusion verify(
            ProjectFile f, Subitem x, String kind, UUID id, int version) {
        var ev = professional.original(x.equipment(), id, version);
        expect(
                Overhaul.qualified(ev)
                        && ev.equipment().equals(x.equipment())
                        && id.equals(ev.id())
                        && kind.equals(ev.kind())
                        && ev.version() == version
                        && !ev.observed().isAfter(s.now())
                        && ev.observed()
                                        .toInstant()
                                        .compareTo(
                                                db.queryForObject(
                                                                "select created_at from project.project where id=?",
                                                                OffsetDateTime.class,
                                                                f.id)
                                                        .toInstant())
                                >= 0
                        && ev.installation()
                                .equals(
                                        occurrences
                                                .require(x.equipment(), x.location(), s.now())
                                                .installationId()));
        var origin = professional.source(x.equipment(), id, version);
        expect(origin.backlog() == null);
        if ("WO".equals(origin.type())) {
            expect(
                    x.order() != null
                            && x.order().equals(origin.source())
                            && origin.version() != null
                            && origin.version() <= work.read(x.order()).version());
        } else if ("PROJECT".equals(origin.type())) {
            expect(
                    f.id.equals(origin.source())
                            && origin.version() != null
                            && origin.version() <= f.version);
            var original =
                    db
                            .query(
                                    "select snapshot from project.revision where doc_id=? and version=?",
                                    (r, n) -> json.readValue(r.getString(1), ProjectFile.class),
                                    f.id,
                                    origin.version())
                            .stream()
                            .findFirst()
                            .orElseThrow(ProjectStore::hidden);
            var bound = ProjectSources.find(original, x.id());
            expect(
                    x.equipment().equals(bound.equipment())
                            && Objects.equals(x.order(), bound.order()));
        } else expect(origin.type() == null && !"NDT".equals(kind) && !"WELD".equals(kind));
        if (ev.moc() != null)
            expect(
                    ev.moc().equals(f.moc)
                            && ev.mocVersion() != null
                            && f.mocVersion != null
                            && moc.status(
                                                    f.moc,
                                                    new MocApi.CreateMocCmd(
                                                            DOC, f.id, f.mocVersion),
                                                    x.equipment())
                                            .version()
                                    == ev.mocVersion());
        return ev;
    }

    private void validateItem(ProjectFile f, Dossier d, Subitem x) {
        validateInspection(x);
        var required = d.requirements.get(x.id());
        expect(required != null);
        var items = d.evidence.getOrDefault(x.id(), Map.of());
        expect(items.keySet().equals(new HashSet<>(required)));
        for (var entry : items.entrySet()) {
            var v = entry.getValue();
            var current = verify(f, x, entry.getKey(), v.id(), v.version());
            expect(current.revision().equals(v.revision()) && current.report().equals(v.report()));
        }
        var latest = new LinkedHashMap<String, Acceptance>();
        for (var a : f.acceptance) if (x.id().equals(a.item())) latest.put(a.kind(), a);
        expect(latest.containsKey("HIDDEN"));
        for (var a : latest.values()) {
            expect("PASSED".equals(a.result()) && a.signature() != null);
            var sig = signatures.getObject().verify(a.signature());
            expect(
                    sig.valid()
                            && "PRJ_FIELD".equals(sig.purpose())
                            && a.person().equals(sig.signerFieldPersonId()));
        }
    }

    public void validate(ProjectFile f, Dossier d) {
        expect(
                records.readyForAcceptance(f)
                        && site.permits(f)
                        && ProjectReadiness.reviewed(f)
                        && site.last(f, "TECH") == f.reviews.size()
                        && site.last(f, "SAFETY") == f.reviews.size());
        for (var x : f.items) {
            var a = d.accepted.get(x.id());
            expect(
                    a != null
                            && x.order().equals(a.order())
                            && x.completion().equals(a.completion())
                            && work.read(a.order()).version() == a.orderVersion()
                            && review.valid(f, a.clearance(), "ITEM", x.id()));
            validateItem(f, d, x);
            expect(a.evidence().equals(d.evidence.getOrDefault(x.id(), Map.of())));
            var revision =
                    db
                            .query(
                                    "select snapshot from project.revision where doc_id=? and action='ta-accept-item' and request->>'item'=? order by version desc limit 1",
                                    (r, n) -> json.readValue(r.getString(1), ProjectFile.class),
                                    f.id,
                                    x.id().toString())
                            .stream()
                            .findFirst()
                            .orElseThrow(ProjectStore::conflict);
            expect(
                    revision.acceptance.stream()
                            .filter(v -> x.id().equals(v.item()))
                            .toList()
                            .equals(
                                    f.acceptance.stream()
                                            .filter(v -> x.id().equals(v.item()))
                                            .toList()));
        }
        if (f.settings.needsPssr()
                && !"CHECKING".equals(d.pssr)
                && !"DRAFT".equals(d.pssr)
                && !"NOT_APPROVED".equals(d.pssr)) {
            expect(
                    "APPROVED".equals(d.pssr)
                            && d.approvalProof != null
                            && StartupReview.complete(d)
                            && StartupReview.reset(f, d)
                            && review.valid(f, d.clearance, "PSSR", null)
                            && signatures.getObject().verify(d.signature).valid());
        }
    }

    private void accept(ProjectFile f, Dossier d, Input c) {
        var x = ProjectSources.find(f, c.item);
        expect(records.readyForAcceptance(f) && x.order().equals(c.order));
        validateItem(f, d, x);
        var original = work.read(x.order());
        expect(
                Objects.equals(c.sourceVersion, original.version())
                        && x.completion().equals(c.source));
        var proof = review.clearance(f, "ITEM", x.id());
        d.accepted.put(
                x.id(),
                new ItemProof(
                        proof,
                        x.id(),
                        x.order(),
                        x.completion(),
                        ids.newId(),
                        original.version(),
                        s.actor().id(),
                        text(c.note),
                        review.attach(f, c.file, false),
                        Map.copyOf(d.evidence.getOrDefault(x.id(), Map.of()))));
    }

    private SignOff record(ProjectFile f, Input c) {
        return new SignOff(s.actor().id(), review.attach(f, c.file, false), text(c.note), s.now());
    }

    static boolean member(ProjectFile f, Dossier d, UUID id) {
        return id != null
                && (id.equals(f.equipment)
                        || f.items.stream().anyMatch(x -> id.equals(x.equipment()))
                        || d.assets.stream().anyMatch(x -> id.equals(x.equipment)));
    }

    private void document(ProjectFile f, Dossier d, Input c) {
        if (!member(f, d, c.equipment)) throw hidden();
        check(c.file != null && d.documents.stream().noneMatch(v -> c.file.equals(v.file())));
        var kind = text(c.kind);
        expect(d.required.contains(kind));
        var file = attachments.getObject().bind(c.file, "EQUIPMENT", c.equipment);
        expect(attached(file, c.equipment));
        d.documents.add(new Submission(kind, c.equipment, file, text(c.title)));
    }

    private boolean attached(UUID file, UUID eq) {
        return files.getObject().forDocument("EQUIPMENT", eq).stream()
                .anyMatch(v -> file.equals(v.id()) && "PROJECT_DOC".equals(v.category()));
    }

    private void archive(ProjectFile f, Dossier d, Input c, String credential) {
        expect(
                d.acceptance != null
                        && d.trial != null
                        && review.valid(f, d.finalClearance, "FINAL", null));
        expect(
                Overhaul.complete(
                        d.required, d.documents.stream().map(Submission::category).toList()));
        for (var v : d.documents)
            expect(member(f, d, v.equipment()) && attached(v.file(), v.equipment()));
        if (Set.of("RENEWAL", "NEW_INSTALL").contains(f.type)) expect(!d.assets.isEmpty());
        for (var row : d.assets) {
            expect(
                    row.equipment != null
                            && row.confirmedBy != null
                            && signatures.getObject().verify(row.signature).valid()
                            && row.input
                                    .getLocationId()
                                    .equals(equipment.get(row.equipment).locationId())
                            && d.documents.stream()
                                    .anyMatch(v -> row.equipment.equals(v.equipment())));
        }
        if ("RENEWAL".equals(f.type)) {
            expect(
                    !d.retired.isEmpty()
                            && (f.equipment == null || d.retired.containsKey(f.equipment)));
            for (var entry : d.retired.entrySet()) {
                var ref = changes.get(entry.getValue());
                expect(
                        entry.getKey().equals(ref.equipmentId())
                                && "SCRAP".equals(ref.changeType())
                                && Set.of("PENDING_APPROVAL", "APPROVED", "DONE")
                                        .contains(ref.status()));
            }
        }
        expect(Overhaul.cleared(d.issues) && !d.archived);
        var note = text(c.note);
        var sig =
                signing.signReview(
                        f, "PRJ_HANDOVER", Map.of("record", d, "note", note), credential);
        d.handover = new SignOff(s.actor().id(), sig, note, s.now());
        d.archived = true;
        f.status = f.settings.stages().contains("POST_EVAL") ? "POST_EVAL" : "CLOSED";
    }

    public void act(ProjectView view, Dossier d, String action, Input c, String credential) {
        var f = view.file();
        switch (action) {
            case "requirements" -> {
                var x = ProjectSources.find(f, c.item);
                check(
                        c.requirements != null
                                && c.requirements.stream().allMatch(k -> k != null && !k.isBlank())
                                && c.requirements.stream().distinct().count()
                                        == c.requirements.size());
                text(c.note);
                expect(!d.accepted.containsKey(x.id()) && !d.evidence.containsKey(x.id()));
                d.requirements.put(x.id(), List.copyOf(c.requirements));
            }
            case "evidence" -> {
                var x = ProjectSources.find(f, c.item);
                check(c.sourceVersion != null && c.source != null);
                expect(
                        d.requirements.getOrDefault(x.id(), List.of()).contains(c.kind)
                                && !d.accepted.containsKey(x.id()));
                var ev = verify(f, x, c.kind, c.source, c.sourceVersion);
                expect(
                        d.evidence.entrySet().stream()
                                .noneMatch(
                                        k ->
                                                !k.getKey().equals(x.id())
                                                        && k.getValue().values().stream()
                                                                .anyMatch(
                                                                        v ->
                                                                                ev.revision()
                                                                                        .equals(
                                                                                                v
                                                                                                        .revision()))));
                d.evidence.computeIfAbsent(x.id(), k -> new LinkedHashMap<>()).put(c.kind, ev);
            }
            case "accept-item" -> accept(f, d, c);
            case "final-stage" -> {
                validate(f, d);
                expect(!f.settings.needsPssr() || "APPROVED".equals(d.pssr));
                f.status = "FINAL_ACCEPT";
            }
            case "trial" -> {
                validate(f, d);
                d.trial = record(f, c);
            }
            case "accept-project" -> {
                validate(f, d);
                expect(
                        d.trial != null
                                && Overhaul.cleared(d.issues)
                                && (!f.settings.needsPssr() || "APPROVED".equals(d.pssr)));
                d.finalClearance = review.clearance(f, "FINAL", null);
                d.acceptance = record(f, c);
                d.finished = s.today();
                check(
                        c.date != null
                                && !c.date.isAfter(s.today())
                                && (d.started == null || !c.date.isAfter(d.started)));
                d.started = c.date;
                f.status = "HANDOVER";
            }
            case "checklist" -> {
                check(c.responses != null && !f.settings.requiredDocs().isEmpty());
                var required = new LinkedHashSet<String>();
                for (var entry : f.settings.requiredDocs()) {
                    if (!entry.startsWith("?")) required.add(entry);
                    else {
                        var name = entry.substring(1);
                        var reason = text(c.responses.get(name));
                        if ("适用".equals(reason)) required.add(name);
                        else check(reason.startsWith("不适用，") && reason.length() > "不适用，".length());
                        d.applicability.put(name, reason);
                    }
                }
                expect(!required.isEmpty());
                d.required = List.copyOf(required);
            }
            case "document" -> document(f, d, c);
            case "confirm-asset", "new-asset", "create-asset", "submit-asset", "retire" ->
                    asset(f, d, action, c, credential);
            case "archive" -> archive(f, d, c, credential);
            case "evaluate-contractor" -> {
                expect(f.contracts.stream().anyMatch(v -> v.id().equals(c.target)));
                d.contractors.put(c.target, text(c.note));
            }
            case "evaluate" -> {
                expect(
                        d.archived
                                && view.expenses().complete()
                                && view.expenses().budget() != null
                                && d.finished != null
                                && d.started != null
                                && f.contracts.stream()
                                        .allMatch(v -> d.contractors.containsKey(v.id())));
                check(c.responses != null);
                for (var k : List.of("工期", "费用", "质量", "安全", "经验"))
                    d.evaluationNotes.put(k, text(c.responses.get(k)));
                d.evaluation = record(f, c);
                f.status = "CLOSED";
            }
            default -> throw denied();
        }
    }

    public void after(ProjectFile f, String action) {
        if ("archive".equals(action)) {
            s.require("project:manage");
            for (var x : f.items) {
                records.receipt(f, x);
                if (x.backlog() != null || f.sourceId != null && x.equals(f.items.getFirst()))
                    originals.returnAfterHandover(f.id, x.id(), f.version);
            }
        }
        if ("CLOSED".equals(f.status)) {
            moc.completed(DOC, f.id);
            if ("TECH_REFORM".equals(f.type)) {
                var set = new LinkedHashSet<UUID>();
                if (f.equipment != null) set.add(f.equipment);
                for (var x : f.items) set.add(x.equipment());
                for (var id : set) history.getObject().recordEvent(event(f, id));
            }
        }
    }

    private Request event(ProjectFile f, UUID equipment) {
        return db
                .query(
                        "select id,created_at from project.revision where doc_id=? and version=? and created_by=? and action in ('ta-evaluate','ta-archive') and snapshot->>'status'='CLOSED'",
                        (r, n) ->
                                new Request(
                                        DOC,
                                        f.id,
                                        r.getObject(1, UUID.class),
                                        equipment,
                                        WriteKind.EVENT,
                                        json.createObjectNode()
                                                .put("title", f.title)
                                                .put("eventType", "MODIFICATION")
                                                .put(
                                                        "occurredAt",
                                                        r.getObject(2, OffsetDateTime.class)
                                                                .toInstant()
                                                                .toString())),
                        f.id,
                        f.version,
                        s.actor().id())
                .stream()
                .findFirst()
                .orElseThrow(ProjectStore::denied);
    }

    public String docType() {
        return DOC;
    }

    public Authorization verify(Request req) {
        var user = s.require("project:manage");
        var f = s.get(req.docId(), true);
        if (!"CLOSED".equals(f.status)
                || !"TECH_REFORM".equals(f.type)
                || !(req.equipmentId().equals(f.equipment)
                        || f.items.stream().anyMatch(x -> req.equipmentId().equals(x.equipment())))
                || !event(f, req.equipmentId()).equals(req)) throw denied();
        return new Authorization(req, user.id(), user.username(), f.number, null);
    }
}
