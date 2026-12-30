package com.plant.eam.knowledge.app;

import static com.plant.eam.knowledge.app.LibraryAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.knowledge.domain.DrawingPolicy;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.search.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class Drawings {
    private final JdbcTemplate db;
    private final LibraryAccess gate;
    private final DrawingAccess visibility;
    private final EquipmentApi equipment;
    private final LocationApi locations;
    private final DataScopeChecker checkScope;
    private final UserScopeApi scopes;
    private final FileApi files;
    private final NumberingApi numbers;
    private final RuleEngine rules;
    private final ApprovalService approval;
    private final ApprovalCompletionProofApi proofs;
    private final SearchIndexApi search;
    private final ObjectMapper json;
    private final AuditApi audit;

    public Drawings(
            JdbcTemplate db,
            LibraryAccess gate,
            DrawingAccess visibility,
            EquipmentApi equipment,
            LocationApi locations,
            DataScopeChecker checkScope,
            UserScopeApi scopes,
            FileApi files,
            NumberingApi numbers,
            RuleEngine rules,
            ApprovalService approval,
            ApprovalCompletionProofApi proofs,
            SearchIndexApi search,
            ObjectMapper json,
            AuditApi audit) {
        this.db = db;
        this.gate = gate;
        this.visibility = visibility;
        this.equipment = equipment;
        this.locations = locations;
        this.checkScope = checkScope;
        this.scopes = scopes;
        this.files = files;
        this.numbers = numbers;
        this.rules = rules;
        this.approval = approval;
        this.proofs = proofs;
        this.search = search;
        this.json = json;
        this.audit = audit;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "ArchiveNewDrawing")
    public record NewDrawing(
            @NotNull UUID operation,
            @NotBlank @Size(max = 80) String number,
            @NotBlank @Size(max = 300) String title,
            @NotBlank String category,
            @NotBlank @Size(max = 20) String revision,
            @NotNull UUID equipment,
            UUID location,
            @NotNull UUID dwg,
            UUID pdf,
            @NotBlank @Size(max = 500) String note) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ArchiveDrawingEdition")
    public record DrawingEdition(
            UUID id,
            String number,
            String title,
            String revision,
            String status,
            int version,
            UUID equipment,
            UUID location,
            String tag,
            UUID dwg,
            UUID pdf,
            String note,
            String preview,
            List<String> availableActions) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ArchiveDrawingStep")
    public record DrawingStep(int version, UUID pdf) {}

    public List<DrawingEdition> list(UUID equipmentId, UUID locationId) {
        gate.require("drawing:view");
        return db
                .queryForList(
                        """
            select id from knowledge.drawing_version where (?::uuid is null or equipment_id=?)
              and (?::uuid is null or location_id=?) order by created_at desc,id
            """,
                        UUID.class,
                        equipmentId,
                        equipmentId,
                        locationId,
                        locationId)
                .stream()
                .filter(id -> visibility.allowed(id, true))
                .map(this::get)
                .toList();
    }

    public DrawingEdition get(UUID id) {
        if (!visibility.allowed(id, true)) throw absent();
        return db.query(
                        """
            select v.*,d.drawing_no from knowledge.drawing_version v join knowledge.drawing d on d.id=v.drawing_id where v.id=?
            """,
                        (r, n) -> {
                            var pdf = r.getObject("pdf_file_id", UUID.class);
                            boolean edit =
                                    "DRAFT".equals(r.getString("status"))
                                            && gate.has("drawing:edit")
                                            && visibility
                                                    .scopeOf(id)
                                                    .filter(
                                                            s ->
                                                                    scopes.scopeOf(
                                                                                    gate.actor(),
                                                                                    "DRAWING",
                                                                                    true)
                                                                            .includesDocument(
                                                                                    null, s, true))
                                                    .isPresent()
                                            && gate.actor()
                                                    .equals(r.getObject("created_by", UUID.class));
                            return new DrawingEdition(
                                    id,
                                    r.getString("drawing_no"),
                                    r.getString("title"),
                                    r.getString("version_no"),
                                    r.getString("status"),
                                    r.getInt("version"),
                                    r.getObject("equipment_id", UUID.class),
                                    r.getObject("location_id", UUID.class),
                                    r.getString("tag"),
                                    r.getObject("dwg_file_id", UUID.class),
                                    pdf,
                                    r.getString("change_note"),
                                    DrawingPolicy.preview(pdf),
                                    edit
                                            ? (pdf == null
                                                    ? List.of("supply-pdf")
                                                    : List.of("submit", "supply-pdf"))
                                            : List.of());
                        },
                        id)
                .getFirst();
    }

    private void log(String action, UUID user, UUID id) {
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "knowledge.drawing." + action,
                                "knowledge",
                                "DRAWING",
                                id,
                                user,
                                null,
                                "图纸版本维护",
                                Map.of()))
                == null) throw conflict();
    }

    private void bind(UUID id, UUID file, boolean pdf) {
        files.attachPrivate(file, "DRAWING", id, "DRAWING_SOURCE");
        var source = files.content(file, false);
        String header =
                new String(
                        source.content(),
                        0,
                        Math.min(source.content().length, 6),
                        java.nio.charset.StandardCharsets.US_ASCII);
        check(
                pdf
                        ? "application/pdf".equals(source.mimeType()) && header.startsWith("%PDF-")
                        : Set.of("image/vnd.dwg", "application/acad", "application/x-dwg")
                                        .contains(source.mimeType())
                                && header.matches("AC[0-9]{4}"));
    }

    public DrawingEdition save(NewDrawing form) {
        UUID actor = gate.require("drawing:edit");
        var asset = equipment.get(form.equipment());
        var loc = form.location() == null ? null : locations.get(form.location());
        check(
                Set.of(
                                "PID",
                                "LAYOUT",
                                "EQUIPMENT",
                                "ELECTRICAL",
                                "INSTRUMENT",
                                "PIPING_ISO",
                                "CIVIL",
                                "OTHER")
                        .contains(form.category()));
        if (loc != null
                && (!asset.ownerOrgId().equals(loc.effectiveOwnerOrgId())
                        || !Objects.equals(asset.unitId(), loc.unitId()))) throw absent();
        if (!scopes.scopeOf(actor, "DRAWING", true)
                .includesDocument(
                        null,
                        new DocumentScope(
                                Set.of(asset.ownerOrgId()),
                                asset.specialtyCode(),
                                asset.domainCode(),
                                true,
                                true,
                                true),
                        true)) throw absent();
        db.update(
                "insert into knowledge.drawing(drawing_no,owner_org_id,created_by) values(?,?,?) on conflict do nothing",
                form.number(),
                asset.ownerOrgId(),
                actor);
        var master =
                db
                        .queryForList(
                                "select id from knowledge.drawing where drawing_no=? and owner_org_id=? for update",
                                UUID.class,
                                form.number(),
                                asset.ownerOrgId())
                        .stream()
                        .findFirst()
                        .orElseThrow(LibraryAccess::absent);
        var original = json.writeValueAsString(form);
        var replay =
                db.queryForList(
                        "select id from knowledge.drawing_version where operation=? and created_by=? and original=?::jsonb",
                        UUID.class,
                        form.operation(),
                        actor,
                        original);
        if (!replay.isEmpty()) return get(replay.getFirst());
        for (var prior :
                db.queryForList(
                        "select id from knowledge.drawing_version where drawing_id=? and status='EFFECTIVE'",
                        UUID.class,
                        master)) if (!visibility.allowed(prior, true)) throw absent();
        var id =
                db
                        .queryForList(
                                """
            insert into knowledge.drawing_version(drawing_id,owner_org_id,doc_no,version_no,status,title,category,equipment_id,
             location_id,tag,unit_id,specialty_code,domain_code,dwg_file_id,pdf_file_id,change_note,created_by,operation,original)
             values(?,?,?,?,'DRAFT',?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb) on conflict do nothing returning id
            """,
                                UUID.class,
                                master,
                                asset.ownerOrgId(),
                                numbers.next("DRAWING", Map.of()),
                                form.revision(),
                                form.title(),
                                form.category(),
                                asset.id(),
                                form.location(),
                                loc == null ? null : loc.tagNo(),
                                asset.unitId(),
                                asset.specialtyCode(),
                                asset.domainCode(),
                                form.dwg(),
                                form.pdf(),
                                form.note(),
                                actor,
                                form.operation(),
                                original)
                        .stream()
                        .findFirst()
                        .orElseThrow(LibraryAccess::conflict);
        bind(id, form.dwg(), false);
        if (form.pdf() != null) bind(id, form.pdf(), true);
        log("created", actor, id);
        return get(id);
    }

    public DrawingEdition action(UUID id, String action, DrawingStep step) {
        var who = gate.require("drawing:edit");
        checkScope.requireWrite("DRAWING", id);
        var row =
                db.queryForMap("select * from knowledge.drawing_version where id=? for update", id);
        var v = get(id);
        if (v.version() != step.version() || !v.availableActions().contains(action))
            throw conflict();
        if (action.equals("supply-pdf")) {
            check(step.pdf() != null);
            bind(id, step.pdf(), true);
            db.update(
                    "update knowledge.drawing_version set pdf_file_id=?,version=version+1,updated_at=?,updated_by=? where id=?",
                    step.pdf(),
                    gate.now(),
                    who,
                    id);
        } else {
            var pin = rules.pin(List.of("KB_DRAWING_FLOW")).get("KB_DRAWING_FLOW");
            Map<String, Object> facts = new HashMap<>();
            facts.put("drawing.category", row.get("category"));
            facts.put("drawing.unitId", Objects.toString(row.get("unit_id"), ""));
            var flow =
                    rules.evaluateAndLog("KB_DRAWING_FLOW", pin, new Facts(facts), "DRAWING", id)
                            .outputs()
                            .get("flowCode");
            if (!(flow instanceof String code) || code.isBlank()) throw conflict();
            facts.put("equipment.specialtyCode", row.get("specialty_code"));
            facts.put("ownerOrgId", row.get("owner_org_id"));
            var instance =
                    approval.start(
                            new StartApproval(
                                    "DRAWING",
                                    id,
                                    (String) row.get("doc_no"),
                                    "图纸审核",
                                    "APPROVAL",
                                    code,
                                    facts,
                                    who));
            db.update(
                    "insert into knowledge.drawing_review(subject,revision,instance_id,rule_id,created_by) values(?,?,?,?,?)",
                    id,
                    v.version() + 1,
                    instance,
                    pin,
                    who);
            db.update(
                    "update knowledge.drawing_version set status='PENDING_REVIEW',updated_by=?,version=version+1,updated_at=? where id=?",
                    who,
                    gate.now(),
                    id);
        }
        log(action, who, id);
        return get(id);
    }

    @org.springframework.modulith.events.ApplicationModuleListener(
            condition =
                    ApprovalDelivery.REPLAY_OR
                            + "#p0.docType() == 'DRAWING' and #p0.gateCode() == 'APPROVAL'")
    public void completed(ApprovalCompleted event) {
        if (event.result() == null
                || !"DRAWING".equals(event.docType())
                || !"APPROVAL".equals(event.gateCode())) return;
        var id = event.docId();
        var bound =
                db.queryForList(
                        """
            select v.drawing_id from knowledge.drawing_version v join knowledge.drawing_review a on a.subject=v.id
            where v.id=? and v.status='PENDING_REVIEW' and v.version=a.revision and a.instance_id=? and a.result is null for update
            """,
                        UUID.class,
                        id,
                        event.instanceId());
        if (bound.isEmpty()) return;
        var proof = proofs.prove(event).orElseThrow(LibraryAccess::conflict);
        proof.verify();
        db.update(
                "update knowledge.drawing_review set result=?,completion_id=?,updated_at=?,version=version+1 where instance_id=?",
                event.result().name(),
                proof.completionId(),
                gate.now(),
                event.instanceId());
        boolean approved = event.result() == ApprovalResult.APPROVED;
        if (approved) {
            db.update(
                    "update knowledge.drawing set current_version_id=?,version=version+1,updated_at=? where id=?",
                    id,
                    gate.now(),
                    bound.getFirst());
            db.update(
                    "update knowledge.drawing_version set status='SUPERSEDED',version=version+1,updated_at=? where drawing_id=? and status='EFFECTIVE'",
                    gate.now(),
                    bound.getFirst());
        }
        db.update(
                "update knowledge.drawing_version set status=?,effective_at=?,version=version+1,updated_at=? where id=?",
                approved ? "EFFECTIVE" : "DRAFT",
                approved ? gate.now() : null,
                gate.now(),
                id);
        if (approved) search.upsert(visibility.load(id).getFirst());
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "knowledge.drawing.review",
                                "knowledge",
                                "DRAWING",
                                id,
                                null,
                                null,
                                "图纸审核回执",
                                Map.of("result", event.result().name())))
                == null) throw conflict();
        proof.verify();
    }

    public String preview(UUID id) {
        var drawing = get(id);
        if (drawing.pdf() == null) throw absent();
        var payload = files.content(drawing.pdf(), false);
        if (!"application/pdf".equals(payload.mimeType()) || !visibility.allowed(id, true))
            throw absent();
        return Base64.getEncoder().encodeToString(payload.content());
    }
}
