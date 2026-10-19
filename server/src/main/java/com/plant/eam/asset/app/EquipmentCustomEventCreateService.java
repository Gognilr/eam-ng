package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.attr.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@NoDataScope(
        reason =
                "Q-538：固定record/父WRITE/version行锁；真实当前模板与REF/FILE经拥有方API；只绑定自有设备/事件/安装历史，审计后和提交前完整复核")
public class EquipmentCustomEventCreateService {
    // hardcode-ok: B01 equipment_event列容量。
    private static final int CODE_LIMIT = 40, TITLE_LIMIT = 200;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final EquipmentValuesService values;
    private final ClassScopedValuesApi templates;
    private final FileBusinessReferenceApi files;
    private final AuditApi audit;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final EquipmentEventActions actions;

    public EquipmentCustomEventCreateService(
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            EquipmentValuesService values,
            ClassScopedValuesApi templates,
            FileBusinessReferenceApi files,
            AuditApi audit,
            Ids ids,
            Clock clock,
            ObjectMapper mapper,
            EquipmentEventActions actions) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.values = values;
        this.templates = templates;
        this.files = files;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.mapper = mapper;
        this.actions = actions;
    }

    @Transactional
    public EquipmentEventCreatedRef create(UUID id, EquipmentCustomEventCreateRequest request) {
        var locked = guard.lockForRecord(id, request == null ? null : request.getVersion());
        if (request == null
                || request.getRecordTypeCode() == null
                || request.getRecordTypeCode().isBlank()
                || request.getRecordTypeCode().length() > CODE_LIMIT
                || request.getOccurredAt() == null
                || request.getTitle() == null
                || request.getTitle().isBlank()
                || request.getTitle().length() > TITLE_LIMIT
                || request.getAttrVersionId() == null
                || request.getAttrs() == null
                || !request.getAttrs().isObject()) throw new BizException(CommonErrors.BAD_REQUEST);
        String code = request.getRecordTypeCode(),
                title = request.getTitle(),
                description = request.getDescription();
        UUID templateId = request.getAttrVersionId();
        JsonNode input = request.getAttrs(), original = preserved(id);
        var template = templates.requireRecord(locked.equipment().classId(), templateId, code);
        UUID eventId = ids.newId();
        var validated = values.record(id, request.getVersion(), code, eventId, templateId, input);
        var occurredAt = request.getOccurredAt().truncatedTo(ChronoUnit.MICROS);
        JsonNode position = position(id, occurredAt);
        UUID location =
                position.isEmpty()
                        ? null
                        : UUID.fromString(position.get(0).get("location_id").asString());
        authorize(locked, request.getVersion());
        if (!original.equals(preserved(id))) throw changed();
        var principal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        var at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        jdbc.update(
                "insert into asset.equipment_event(id,created_at,created_by,equipment_id,location_id,event_type,record_type_code,occurred_at,title,description,attrs,attr_version_id,operator_id,operator_name) values(?,?,?,?,?,'CUSTOM',?,?,?,?,cast(? as jsonb),?,?,?)",
                eventId,
                at,
                locked.actorId(),
                id,
                location,
                code,
                occurredAt,
                title,
                description,
                validated.values().toString(),
                templateId,
                locked.actorId(),
                principal.getUsername());
        if (jdbc.update(
                        "update asset.equipment set updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                        at,
                        locked.actorId(),
                        id,
                        request.getVersion())
                != 1) throw changed();
        int next = Math.addExact(request.getVersion(), 1);
        authorize(locked, next);
        if (!original.equals(preserved(id))) throw changed();
        Snapshot frozen = snapshot(id, eventId);
        Runnable verify =
                () ->
                        recheck(
                                locked,
                                next,
                                code,
                                eventId,
                                templateId,
                                input,
                                occurredAt,
                                position,
                                template,
                                validated,
                                original,
                                frozen);
        var fileIds = new TreeSet<UUID>();
        for (var field : validated.referenceValues().getOrDefault("FILE", Map.of()).values())
            for (var file : field) fileIds.add(UUID.fromString(file.asString()));
        for (UUID file : fileIds) {
            if (!file.equals(files.bind(file, "EQUIPMENT_EVENT", eventId)))
                throw new BizException(CommonErrors.ACCESS_DENIED);
            verify.run();
        }
        verify.run();
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.equipment.event.create",
                        "asset",
                        "EQUIPMENT",
                        id,
                        locked.actorId(),
                        principal.getUsername(),
                        "新增设备专属履历",
                        Map.of(
                                "eventId",
                                eventId,
                                "recordTypeCode",
                                code,
                                "templateVersionId",
                                templateId,
                                "oldVersion",
                                request.getVersion(),
                                "newVersion",
                                next)));
        verify.run();
        var found =
                jdbc.query(
                        "select * from asset.equipment_event where id=? and equipment_id=?",
                        (rs, n) -> EquipmentEventRows.read(rs, mapper),
                        eventId,
                        id);
        if (found.size() != 1) throw changed();
        var parent = guard.lockForRecord(id, next);
        var event =
                found.getFirst()
                        .withActions(
                                actions.actions(
                                        locked.actorId(), parent.equipment(), found.getFirst()));
        verify.run();
        EquipmentCommandReceipts.beforeCommit(jdbc, mapper, id, eventId, verify);
        return new EquipmentEventCreatedRef(id, next, event);
    }

    private void recheck(
            EquipmentStatusWriteGuard.LockedEquipment locked,
            int next,
            String code,
            UUID eventId,
            UUID templateId,
            JsonNode input,
            OffsetDateTime occurredAt,
            JsonNode position,
            TemplateVersionRef template,
            ClassScopedValuesResult validated,
            JsonNode original,
            Snapshot frozen) {
        UUID id = locked.equipment().id();
        authorize(locked, next);
        if (!original.equals(preserved(id)) || !frozen.equals(snapshot(id, eventId)))
            throw changed();
        if (!position.equals(position(id, occurredAt))
                || !template.equals(
                        templates.requireRecord(locked.equipment().classId(), templateId, code)))
            throw changed();
        if (!validated.equals(values.record(id, next, code, eventId, templateId, input)))
            throw changed();
        authorize(locked, next);
        if (!frozen.equals(snapshot(id, eventId))) throw changed();
    }

    private void authorize(EquipmentStatusWriteGuard.LockedEquipment original, int version) {
        var current = guard.lockForRecord(original.equipment().id(), version);
        if (!original.actorId().equals(current.actorId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!original.equipment()
                .withStatuses(
                        original.equipment().useStatus(),
                        original.equipment().techStatus(),
                        version)
                .equals(current.equipment())) throw changed();
    }

    private JsonNode position(UUID id, OffsetDateTime at) {
        var rows =
                jdbc.queryForList(
                        "select to_jsonb(h) from asset.install_hist h where equipment_id=? and installed_at<=? and (removed_at is null or ?<removed_at) order by id for share of h",
                        String.class,
                        id,
                        at,
                        at);
        if (rows.size() > 1) throw changed();
        var result = mapper.createArrayNode();
        for (String row : rows) result.add(mapper.readTree(row));
        return result;
    }

    private JsonNode preserved(UUID id) {
        var row = (ObjectNode) single("select to_jsonb(e) from asset.equipment e where id=?", id);
        row.remove(List.of("updated_at", "updated_by", "version", "sync_seq"));
        return row;
    }

    private Snapshot snapshot(UUID id, UUID eventId) {
        return new Snapshot(
                single("select to_jsonb(e) from asset.equipment e where id=?", id),
                single(
                        "select to_jsonb(e) from asset.equipment_event e where id=? and equipment_id=?",
                        eventId,
                        id));
    }

    private JsonNode single(String sql, Object... arguments) {
        var rows = jdbc.queryForList(sql, String.class, arguments);
        if (rows.size() != 1) throw changed();
        return mapper.readTree(rows.getFirst());
    }

    private record Snapshot(JsonNode parent, JsonNode event) {}

    private BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
