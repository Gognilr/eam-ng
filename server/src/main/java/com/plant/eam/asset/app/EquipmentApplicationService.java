package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.app.EquipmentMasterReviews.Line;
import com.plant.eam.attr.api.AttrTemplateApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Q-640 仅在原核对记录之上保存单笔办理材料，申请人不向服务端传审批结果。 */
@Service
@Transactional
public class EquipmentApplicationService {
    private final EquipmentCreationService creation;
    private final EquipmentUpdateService updates;
    private final EquipmentMasterReviews reviews;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ClassificationQueryService classes;
    private final AttrTemplateApi templates;

    public EquipmentApplicationService(
            EquipmentCreationService creation,
            EquipmentUpdateService updates,
            EquipmentMasterReviews reviews,
            JdbcTemplate db,
            ObjectMapper json,
            ClassificationQueryService classes,
            AttrTemplateApi templates) {
        this.creation = creation;
        this.updates = updates;
        this.reviews = reviews;
        this.db = db;
        this.json = json;
        this.classes = classes;
        this.templates = templates;
    }

    public record SingleEquipmentInput(
            UUID equipmentId,
            @Valid EquipmentCreateRequest create,
            @Valid EquipmentUpdateRequest update,
            @Size(max = 500) String reason,
            UUID previousId) {}

    public record EquipmentPreview(JsonNode changes, List<String> availableActions) {}

    public record SingleEquipmentView(
            UUID id,
            UUID instanceId,
            UUID equipmentId,
            String name,
            String reason,
            OffsetDateTime submittedAt,
            String result,
            UUID previousId,
            JsonNode changes,
            JsonNode requestBody,
            List<String> availableActions) {}

    public record EquipmentApplications(
            List<SingleEquipmentView> applications, List<String> availableActions) {}

    public record EquipmentModelChoice(
            UUID modelId, String modelNo, UUID manufacturerId, String manufacturer) {}

    public record EquipmentFormTemplate(
            UUID versionId, JsonNode fields, List<EquipmentModelChoice> models) {}

    private record Entry(
            UUID id,
            UUID instance,
            String reason,
            UUID previous,
            String result,
            OffsetDateTime submittedAt,
            Line line,
            JsonNode body,
            UUID reviewer,
            boolean completed,
            boolean applied,
            boolean replaced) {}

    private static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    private static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    public EquipmentFormTemplate template(UUID id) {
        if (!classes.get(id).enabled()) throw missing();
        var version =
                templates
                        .templateFor("EQUIP_CLASS", id.toString())
                        .orElseThrow(EquipmentApplicationService::missing);
        var models =
                db.query(
                        """
          select m.id,m.model_no,v.id,v.name from asset.model m
          join asset.manufacturer v on v.id=m.manufacturer_id
          where m.class_id=? and m.enabled and v.enabled order by v.name,m.model_no,m.id
        """,
                        (rs, n) ->
                                new EquipmentModelChoice(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getObject(3, UUID.class),
                                        rs.getString(4)),
                        id);
        if (!classes.get(id).enabled()) throw missing();
        return new EquipmentFormTemplate(
                version.versionId(), version.definition().path("fields"), models);
    }

    private List<Entry> find(UUID id) {
        return db.query(
                """
         select r.id,r.instance_id,a.reason,a.previous_id,r.result,r.submitted_at,l.snapshot::text,
         a.request_body::text,r.reviewer_id,r.completion_id is not null,l.applied_at is not null,
         exists(select 1 from asset.equipment_application x where x.previous_id=r.id)
         from asset.equipment_application a join asset.equipment_review r on a.review_id=r.id
         join asset.equipment_review_line l on l.review_id=r.id and l.origin='SINGLE'
         where r.applicant_id=? and ((?::uuid is null and l.applied_at is null) or r.id=?)
         order by r.submitted_at desc,r.id desc
        """,
                (rs, n) ->
                        new Entry(
                                rs.getObject(1, UUID.class),
                                rs.getObject(2, UUID.class),
                                rs.getString(3),
                                rs.getObject(4, UUID.class),
                                rs.getString(5),
                                rs.getObject(6, OffsetDateTime.class),
                                json.readValue(rs.getString(7), Line.class),
                                json.readTree(rs.getString(8)),
                                rs.getObject(9, UUID.class),
                                rs.getBoolean(10),
                                rs.getBoolean(11),
                                rs.getBoolean(12)),
                reviews.actor(),
                id,
                id);
    }

    private Entry owned(UUID id) {
        UUID user = reviews.actor();
        if (db.query(
                                "select id from asset.equipment_review where id=? and applicant_id=? for update",
                                (rs, n) -> rs.getObject(1, UUID.class),
                                id,
                                user)
                        .size()
                != 1) throw missing();
        var rows = find(id);
        if (rows.size() != 1) throw missing();
        var row = rows.getFirst();
        if (row.applied) throw conflict();
        if (!reviews.authorized(user, "asset:equipment:edit", row.line)) throw missing();
        return row;
    }

    public void withdraw(UUID id) {
        var row = owned(id);
        if (!actions(row).contains("withdraw")) throw conflict();
        reviews.withdraw(id);
    }

    private List<String> actions(Entry row) {
        if (row.applied || row.replaced) return List.of();
        if ("PENDING".equals(row.result) && reviews.withdrawable(row.id))
            return List.of("withdraw");
        if ("RETURNED".equals(row.result) || "REJECTED".equals(row.result))
            return List.of("revise");
        if ("APPROVED".equals(row.result)
                && row.completed
                && row.reviewer != null
                && !row.reviewer.equals(reviews.actor())
                && reviews.authorized(row.reviewer, "asset:equipment:confirm", row.line))
            return List.of("apply");
        return List.of();
    }

    private JsonNode diff(Line line) {
        var result = json.createObjectNode();
        for (String field : line.after().propertyNames()) {
            var after = line.after().get(field);
            var before = line.before() == null ? null : line.before().get(field);
            if (Objects.equals(before, after) || (before == null && after.isNull())) continue;
            var entry = result.putObject(field);
            if (before != null) entry.set("before", before);
            entry.set("after", after);
        }
        return result;
    }

    public EquipmentApplications mine() {
        var user = reviews.actor();
        var rows = new ArrayList<SingleEquipmentView>();
        for (var row : find(null)) {
            var line = row.line;
            if (!reviews.authorized(user, "asset:equipment:edit", line)) continue;
            var allowed = actions(row);
            rows.add(
                    new SingleEquipmentView(
                            row.id,
                            row.instance,
                            line.equipment(),
                            line.after().path("name").asText(),
                            row.reason,
                            row.submittedAt,
                            row.result,
                            row.previous,
                            diff(line),
                            allowed.contains("revise") ? row.body : null,
                            allowed));
        }
        return new EquipmentApplications(rows, List.of("create"));
    }

    private Line prepare(SingleEquipmentInput request) {
        if (request.previousId() != null) {
            var previous = owned(request.previousId());
            if (!actions(previous).contains("revise")
                    || !Objects.equals(previous.line.equipment(), request.equipmentId()))
                throw conflict();
        }
        var list = new ArrayList<Line>();
        if (request.equipmentId() == null && request.create() != null && request.update() == null) {
            creation.process(request.create(), "SINGLE", list);
        } else if (request.equipmentId() != null
                && request.create() == null
                && request.update() != null) {
            updates.process(request.equipmentId(), request.update(), "FORM", list);
        } else throw bad();
        var l = list.getFirst();
        var line =
                new Line(
                        "SINGLE",
                        l.equipment(),
                        l.owner(),
                        l.specialty(),
                        l.domain(),
                        l.version(),
                        l.before(),
                        l.after());
        if (!reviews.authorized(reviews.actor(), "asset:equipment:edit", line)) throw missing();
        reviews.validateSnapshot(line);
        if (diff(line).isEmpty()) throw bad();
        return line;
    }

    private boolean important(Line line) {
        return line.equipment() == null || reviews.important(line.before(), line.after());
    }

    public EquipmentPreview preview(SingleEquipmentInput request) {
        var line = prepare(request);
        return new EquipmentPreview(diff(line), List.of(important(line) ? "submit" : "save"));
    }

    public UUID submit(SingleEquipmentInput request) {
        return submit(request, prepare(request));
    }

    // Q-691：复用单笔原件、变更分级和审批。来源只由服务端以核对单生成。
    UUID submitVerification(
            VerificationStore.Entry row, EquipmentUpdateRequest update, String reason) {
        var request =
                new SingleEquipmentInput(row.target().equipmentId(), null, update, reason, null);
        var line = prepare(request);
        return submit(
                request,
                new Line(
                        row.origin(),
                        line.equipment(),
                        line.owner(),
                        line.specialty(),
                        line.domain(),
                        line.version(),
                        line.before(),
                        line.after()));
    }

    private UUID submit(SingleEquipmentInput request, Line line) {
        if (!important(line) || request.reason() == null || request.reason().isBlank()) throw bad();
        ObjectNode body =
                json.valueToTree(line.equipment() == null ? request.create() : request.update());
        if (request.update() != null) {
            for (var field : request.update().suppliedFields()) {
                if (!body.has(field)) body.putNull(field);
            }
            for (var key : List.copyOf(body.propertyNames())) {
                if (!key.equals("version") && !request.update().provided(key)) body.remove(key);
            }
        }
        UUID id = reviews.submit(List.of(line));
        db.update(
                "insert into asset.equipment_application(review_id,previous_id,request_body,reason) values(?,?,?::jsonb,?)",
                id,
                request.previousId(),
                body.toString(),
                request.reason().strip());
        return id;
    }

    EquipmentUpdatedRef applyVerification(VerificationStore.Entry row) {
        var originals =
                db.query(
                        """
             select a.request_body::text from asset.equipment_application a
             join asset.equipment_review r on r.id=a.review_id
             join asset.equipment_review_line l on l.review_id=r.id
             where r.id=? and r.applicant_id=? and r.result='APPROVED' and l.origin=? and l.applied_at is null
             for update of r,l
             """,
                        (rs, n) -> json.readValue(rs.getString(1), EquipmentUpdateRequest.class),
                        row.reviewId(),
                        reviews.actor(),
                        row.origin());
        if (originals.size() != 1) throw conflict();
        return updates.process(
                row.target().equipmentId(), originals.getFirst(), row.origin(), null);
    }

    public EquipmentUpdatedRef apply(UUID id) {
        var row = owned(id);
        if (!actions(row).contains("apply")) throw conflict();
        EquipmentUpdatedRef result;
        if (row.line.equipment() == null) {
            var created = creation.create(json.treeToValue(row.body, EquipmentCreateRequest.class));
            result = new EquipmentUpdatedRef(created.equipmentId(), created.version());
        } else
            result =
                    updates.update(
                            row.line.equipment(),
                            json.treeToValue(row.body, EquipmentUpdateRequest.class));
        // 必须是这一笔被消费，其他批准件或分级漂移均不能替代。
        if (!find(id).getFirst().applied) throw conflict();
        return result;
    }
}
