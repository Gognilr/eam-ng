package com.plant.eam.asset.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.ClassScopedValuesApi;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Q-638：审批结果只确认原快照，原申请人实际写入时再次核对双方权限与版本。 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class EquipmentMasterReviews {
    private static final String DOC = "EQUIP_MASTER",
            GATE = "APPROVAL",
            FLOW = "ASSET_MASTER_CONFIRM";
    private static final String EDIT = "asset:equipment:edit", CONFIRM = "asset:equipment:confirm";
    private static final Set<String> ORDINARY =
            Set.of("name", "remark", "dynamic_seal_count", "static_seal_count");
    private final JdbcTemplate db;
    private final VerificationAccess verifications;
    private final Ids ids;
    private final Clock clock;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final ApprovalQueryApi queries;
    private final ApprovalService approvals;
    private final ApprovalCompletionProofApi proofs;
    private final ClassScopedValuesApi templates;
    private final ObjectMapper json;

    public EquipmentMasterReviews(
            JdbcTemplate db,
            Ids ids,
            Clock clock,
            PermissionApi permissions,
            UserScopeApi scopes,
            ApprovalQueryApi queries,
            ApprovalService approvals,
            ApprovalCompletionProofApi proofs,
            ClassScopedValuesApi templates,
            ObjectMapper json,
            VerificationAccess verifications) {
        this.verifications = verifications;
        this.db = db;
        this.ids = ids;
        this.clock = clock;
        this.permissions = permissions;
        this.scopes = scopes;
        this.queries = queries;
        this.approvals = approvals;
        this.proofs = proofs;
        this.templates = templates;
        this.json = json;
    }

    private static BizException denied() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException required() {
        return new BizException(AssetErrors.EQUIPMENT_REVIEW_REQUIRED);
    }

    UUID actor() {
        var a = SecurityContextHolder.getContext().getAuthentication();
        if (a == null || !a.isAuthenticated() || !(a.getPrincipal() instanceof UserPrincipal u))
            throw denied();
        return u.userId();
    }

    record Line(
            String origin,
            UUID equipment,
            UUID owner,
            String specialty,
            String domain,
            Integer version,
            JsonNode before,
            JsonNode after) {}

    private record Review(
            UUID id,
            UUID applicant,
            UUID instance,
            UUID reviewer,
            String result,
            OffsetDateTime at) {}

    public record EquipmentReviewView(
            UUID id,
            UUID instanceId,
            String result,
            OffsetDateTime submittedAt,
            List<JsonNode> changes,
            List<String> availableActions) {}

    boolean important(JsonNode before, JsonNode after) {
        for (String name : after.propertyNames()) {
            if (ORDINARY.contains(name) || Objects.equals(before.get(name), after.get(name)))
                continue;
            if (!name.equals("parameters")) return true;
            var old = before.path(name);
            var updated = after.path(name);
            if (!old.path("attr_version_id").equals(updated.path("attr_version_id"))) return true;
            var definition =
                    templates
                            .requireFields(
                                    UUID.fromString(after.path("class_id").asText()),
                                    UUID.fromString(updated.path("attr_version_id").asText()))
                            .definition();
            var allowed = new HashSet<String>();
            for (var field : definition.path("fields"))
                if ("ORDINARY".equals(field.path("reviewLevel").asText()))
                    allowed.add(field.path("code").asText());
            var keys = new HashSet<>(old.path("attrs").propertyNames());
            keys.addAll(updated.path("attrs").propertyNames());
            for (var key : keys)
                if (!allowed.contains(key)
                        && !Objects.equals(
                                old.path("attrs").get(key), updated.path("attrs").get(key)))
                    return true;
        }
        return false;
    }

    Line change(String origin, EquipmentRef e, JsonNode before, JsonNode after) {
        return new Line(
                origin,
                e.id(),
                e.ownerOrgId(),
                e.specialtyCode(),
                e.domainCode(),
                e.version(),
                before,
                after);
    }

    Line creation(
            String origin,
            UUID owner,
            String specialty,
            String domain,
            EquipmentCreateRequest request) {
        var after = (tools.jackson.databind.node.ObjectNode) json.valueToTree(request);
        if (origin.startsWith("PIPELINE/")) {
            var plans =
                    db.query(
                            """
                    select unit_code,area_code,position_code,tag_no
                    from asset.pipeline_position_plan where id=? and class_id=? and created_by=?
                    """,
                            (rs, n) ->
                                    List.of(
                                            rs.getString(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getString(4)),
                            request.getLocationId(),
                            request.getClassId(),
                            actor());
            if (plans.size() != 1) throw denied();
            var plan = plans.getFirst();
            after.put("unitCode", plan.get(0));
            after.put("areaCode", plan.get(1));
            after.put("positionCode", plan.get(2));
            after.put("pipelineTag", plan.get(3));
        }
        return new Line(origin, null, owner, specialty, domain, null, null, after);
    }

    boolean authorized(UUID uid, String permission, Line line) {
        if (uid == null || !permissions.has(uid, permission)) return false;
        var filter = scopes.scopeOf(uid, "EQUIPMENT", true);
        var orgs = line.owner == null ? Set.<UUID>of() : Set.of(line.owner);
        UUID target = line.equipment;
        if (filter == null
                || !uid.equals(filter.userId())
                || !"EQUIPMENT".equals(filter.docType())
                || !filter.includesDocument(
                        target,
                        new DocumentScope(orgs, line.specialty, line.domain, true, true, true),
                        true)) return false;
        if (line.origin.startsWith("PIPELINE/")) {
            if (!permissions.has(uid, "asset:location:view")
                    || !permissions.has(uid, "asset:class:view")) return false;
            var plans =
                    db.query(
                            """
                    select unit_id,area_id,class_id from asset.pipeline_position_plan
                    where id=?::uuid and class_id=?::uuid and unit_code=? and area_code=?
                    and position_code=? and tag_no=?
                    """,
                            (rs, n) ->
                                    List.of(
                                            rs.getObject(1, UUID.class),
                                            rs.getObject(2, UUID.class),
                                            rs.getObject(3, UUID.class)),
                            line.after.path("locationId").asText(),
                            line.after.path("classId").asText(),
                            line.after.path("unitCode").asText(),
                            line.after.path("areaCode").asText(),
                            line.after.path("positionCode").asText(),
                            line.after.path("pipelineTag").asText());
            if (plans.size() != 1) return false;
            var plan = plans.getFirst();
            return verifications.covers(uid, "ASSET_LOCATION", plan.get(0), false, null)
                    && verifications.covers(uid, "ASSET_LOCATION", plan.get(1), false, null)
                    && verifications.covers(uid, "ASSET_CLASS", plan.get(2), false, null);
        }
        if (line.equipment == null) return true;
        if (!filter.includesDocument(
                target,
                new DocumentScope(
                        orgs,
                        line.after.path("specialty_code").asText(),
                        line.after.path("domain_code").asText(),
                        true,
                        true,
                        true),
                true)) return false;
        return Boolean.TRUE.equals(
                db.queryForObject(
                        """
           select exists(select 1 from asset.equipment where id=? and version=? and owner_org_id is not distinct from ? and specialty_code=? and domain_code=?)
           """,
                        Boolean.class,
                        target,
                        line.version,
                        line.owner,
                        line.specialty,
                        line.domain));
    }

    boolean withdrawable(UUID review) {
        var actor = actor();
        var ids =
                db.queryForList(
                        """
                select instance_id from asset.equipment_review where id=? and applicant_id=?
                and result='PENDING' and instance_id is not null
                """,
                        UUID.class,
                        review,
                        actor);
        if (ids.size() != 1) return false;
        var instance = queries.current(DOC, review, GATE).orElse(null);
        return instance != null
                && ids.getFirst().equals(instance.id())
                && actor.equals(instance.applicantUserId())
                && "RUNNING".equals(instance.status())
                && instance.history().stream()
                        .noneMatch(h -> Set.of("APPROVE", "REJECT", "RETURN").contains(h.action()));
    }

    void withdraw(UUID review) {
        if (!withdrawable(review)) throw denied();
        var instance =
                queries.current(DOC, review, GATE).orElseThrow(EquipmentMasterReviews::denied);
        if (lines(review).stream().anyMatch(line -> !authorized(actor(), EDIT, line)))
            throw denied();
        approvals.withdraw(instance.id());
        if (!Boolean.TRUE.equals(
                db.queryForObject(
                        """
                select exists(select 1 from asset.equipment_review where id=? and instance_id=?
                and applicant_id=? and result='WITHDRAWN')
                """,
                        Boolean.class,
                        review,
                        instance.id(),
                        actor()))) throw denied();
    }

    void validateSnapshot(Line line) {
        var target = line.after;
        boolean create = line.equipment == null;
        var serial = target.path(create ? "serialNo" : "serial_no");
        if (!serial.isNull()
                && !serial.isMissingNode()
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                """
            select exists(select 1 from asset.equipment where manufacturer_id=?::uuid and model_id=?::uuid and serial_no=? and id is distinct from ?::uuid)
            """,
                                Boolean.class,
                                target.path(create ? "manufacturerId" : "manufacturer_id").asText(),
                                target.path(create ? "modelId" : "model_id").asText(),
                                serial.asText(),
                                line.equipment)))
            throw new BizException(AssetErrors.EQUIPMENT_DUPLICATE);
        if (create || !Objects.equals(line.before.get("parameters"), target.get("parameters"))) {
            var cls = UUID.fromString(target.path(create ? "classId" : "class_id").asText());
            var ref =
                    create
                            ? target.path("attrVersionId")
                            : target.path("parameters").path("attr_version_id");
            templates.requireFields(cls, UUID.fromString(ref.asText()));
        }
    }

    UUID submit(List<Line> lines) {
        if (lines.isEmpty()) throw new BizException(CommonErrors.BAD_REQUEST);
        UUID user = actor(), id = ids.newId();
        db.query(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                rs -> {},
                "equipment-review/" + user);
        for (var line : lines) if (!authorized(user, EDIT, line)) throw denied();
        for (Line line : lines) {
            validateSnapshot(line);
            if (Boolean.TRUE.equals(
                    db.queryForObject(
                            """
               select exists(select 1 from asset.equipment_review r join asset.equipment_review_line l on r.id=l.review_id
               where r.applicant_id=? and r.result in ('PENDING','APPROVED') and l.origin=? and l.applied_at is null and l.snapshot=?::jsonb)
               """,
                            Boolean.class,
                            user,
                            line.origin,
                            json.writeValueAsString(line))))
                throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        UUID instance =
                approvals.start(
                        new StartApproval(
                                DOC, id, id.toString(), "设备主档核对", GATE, FLOW, Map.of(), user));
        db.update(
                "insert into asset.equipment_review(id,applicant_id,submitted_at,instance_id) values(?,?,?,?)",
                id,
                user,
                OffsetDateTime.now(clock),
                instance);
        for (var line : lines)
            db.update(
                    "insert into asset.equipment_review_line(id,review_id,origin,snapshot) values(?,?,?,?::jsonb)",
                    ids.newId(),
                    id,
                    line.origin,
                    json.writeValueAsString(line));
        return id;
    }

    private List<Line> lines(UUID review) {
        return db.query(
                "select snapshot::text from asset.equipment_review_line where review_id=? order by id",
                (rs, n) -> json.readValue(rs.getString(1), Line.class),
                review);
    }

    @EventListener
    public void completed(ApprovalCompleted event) {
        if (!DOC.equals(event.docType()) || !GATE.equals(event.gateCode())) return;
        var proof = proofs.prove(event).orElseThrow(EquipmentMasterReviews::denied);
        UUID user = actor();
        var rows =
                db.query(
                        "select applicant_id from asset.equipment_review where id=? and instance_id=? and result='PENDING' for update",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        event.docId(),
                        event.instanceId());
        if (rows.size() != 1) throw denied();
        var applicant = rows.getFirst();
        var all = lines(event.docId());
        for (var line : all) {
            if (!verifications.masterAllowed(event.docId(), user, applicant, line)) throw denied();
        }
        if (event.result() == ApprovalResult.APPROVED) {
            if (user.equals(applicant)
                    || all.isEmpty()
                    || all.stream()
                            .anyMatch(
                                    line ->
                                            !authorized(user, CONFIRM, line)
                                                    || !authorized(applicant, EDIT, line)))
                throw denied();
            for (var line : all) validateSnapshot(line);
        }
        proof.verify();
        if (db.update(
                        "update asset.equipment_review set result=?,reviewer_id=?,completed_at=?,completion_id=? where id=? and result='PENDING'",
                        event.result().name(),
                        user,
                        OffsetDateTime.now(clock),
                        proof.completionId(),
                        event.docId())
                != 1) throw denied();
        proof.verify();
    }

    void verify(Line line, boolean consume) {
        UUID user = actor();
        if (!authorized(user, EDIT, line)) throw denied();
        validateSnapshot(line);
        var rows =
                db.query(
                        """
           select l.id,r.reviewer_id from asset.equipment_review_line l join asset.equipment_review r on r.id=l.review_id
           where r.applicant_id=? and r.result='APPROVED' and r.completion_id is not null and r.reviewer_id<>r.applicant_id
           and l.applied_at is null and l.origin=? and l.snapshot=?::jsonb order by r.submitted_at desc limit 1 for update of l
           """,
                        (rs, n) ->
                                List.of(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)),
                        user,
                        line.origin,
                        json.writeValueAsString(line));
        if (rows.size() != 1 || !authorized(rows.getFirst().get(1), CONFIRM, line))
            throw required();
        if (consume
                && db.update(
                                "update asset.equipment_review_line set applied_at=? where id=? and applied_at is null",
                                OffsetDateTime.now(clock),
                                rows.getFirst().getFirst())
                        != 1) throw required();
    }

    @Transactional(readOnly = true)
    public List<EquipmentReviewView> visible() {
        UUID user = actor();
        if (!permissions.has(user, "asset:equipment:view")) throw denied();
        boolean confirm = permissions.has(user, CONFIRM);
        var pending = new HashSet<UUID>();
        if (confirm)
            queries.todo(user).stream()
                    .filter(task -> DOC.equals(task.docType()))
                    .forEach(task -> pending.add(task.instanceId()));
        var rows =
                db.query(
                        """
          select id,applicant_id,instance_id,reviewer_id,result,submitted_at from asset.equipment_review r
          where (applicant_id=? or (? and result='PENDING')) and exists(select 1 from asset.equipment_review_line l where l.review_id=r.id and l.applied_at is null)
          order by submitted_at desc
          """,
                        (rs, n) ->
                                new Review(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getObject(4, UUID.class),
                                        rs.getString(5),
                                        rs.getObject(6, OffsetDateTime.class)),
                        user,
                        confirm);
        var out = new ArrayList<EquipmentReviewView>();
        for (var row : rows) {
            var all = lines(row.id);
            boolean own = row.applicant.equals(user);
            if (!own && !pending.contains(row.instance)) continue;
            if (all.isEmpty()
                    || all.stream()
                            .anyMatch(
                                    l ->
                                            !authorized(user, own ? EDIT : CONFIRM, l)
                                                    || !verifications.masterAllowed(
                                                            row.id, user, row.applicant, l)))
                continue;
            var data = new ArrayList<JsonNode>();
            for (var line : all) {
                var node = json.createObjectNode();
                if (line.equipment != null) node.put("equipment", line.equipment.toString());
                if (line.version != null) node.put("version", line.version);
                if ("SINGLE".equals(line.origin) || line.origin.startsWith("VERIFY/")) {
                    db.query(
                            "select reason from asset.equipment_application where review_id=?",
                            rs -> {
                                node.put("reason", rs.getString(1));
                            },
                            row.id);
                }
                var diff = node.putObject("changes");
                for (var name : line.after.propertyNames())
                    if (line.before == null
                            || !Objects.equals(line.before.get(name), line.after.get(name))) {
                        var item = diff.putObject(name);
                        if (line.before != null) item.set("before", line.before.get(name));
                        item.set("after", line.after.get(name));
                    }
                data.add(node);
            }
            out.add(
                    new EquipmentReviewView(
                            row.id, row.instance, row.result, row.at, data, List.of()));
        }
        return out;
    }
}
