package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
@NoDataScope(reason = "Q-515：复用可信主体/唯一拥有方/当前WRITE及版本行锁，两条固定状态SQL，审计后设备及履历完整回读")
public class EquipmentStatusChangeService {
    // hardcode-ok: Q-511已确认的手工状态骨架；不作为在册统计或引用规则。
    static final Set<String> MANUAL_USE =
            Set.of("RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE");
    private static final Set<String> ALL_USE =
            Set.of(
                    "RUNNING",
                    "STANDBY",
                    "UNDER_REPAIR",
                    "OUTSOURCED",
                    "IDLE",
                    "SEALED",
                    "PENDING_SCRAP",
                    "SCRAPPED");
    private static final Set<String> TECH = Set.of("GOOD", "DEFECTIVE", "BAD");
    // hardcode-ok: Q-515请求原因容量。
    private static final int REASON_LIMIT = 300;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;
    private final ObjectMapper mapper;
    private final EquipmentStatusActions actions;
    private final ApplicationEventPublisher events;

    public EquipmentStatusChangeService(
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            AuditApi audit,
            Clock clock,
            Ids ids,
            ObjectMapper mapper,
            EquipmentStatusActions actions,
            ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
        this.mapper = mapper;
        this.actions = actions;
        this.events = events;
    }

    @Transactional
    public EquipmentRef setUseStatus(UUID id, EquipmentStatusChangeRequest request) {
        return change(id, request, true);
    }

    @Transactional
    public EquipmentRef setTechStatus(UUID id, EquipmentStatusChangeRequest request) {
        return change(id, request, false);
    }

    private EquipmentRef change(UUID id, EquipmentStatusChangeRequest request, boolean use) {
        var locked = guard.lock(id, request == null ? null : request.version());
        var before = locked.equipment();
        UUID actor = locked.actorId();
        if (request == null
                || request.status() == null
                || !(use ? ALL_USE : TECH).contains(request.status())
                || request.reason() == null
                || request.reason().isBlank()
                || request.reason().length() > REASON_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        String old = use ? before.useStatus() : before.techStatus();
        // 规格：B01 3.2，负责人Q-511/Q-512，当前与目标均受审批保留边界约束。
        if (old.equals(request.status())
                || (use && (!MANUAL_USE.contains(old) || !MANUAL_USE.contains(request.status()))))
            throw new BizException(AssetErrors.EQUIPMENT_STATUS_ACTION_INVALID);
        var original = preserved(id);
        var principal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        String operator = principal.getUsername();
        OffsetDateTime at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int changed =
                use
                        ? jdbc.update(
                                "update asset.equipment set use_status=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                                request.status(),
                                at,
                                actor,
                                id,
                                before.version())
                        : jdbc.update(
                                "update asset.equipment set tech_status=?,updated_at=?,updated_by=?,version=version+1 where id=? and version=?",
                                request.status(),
                                at,
                                actor,
                                id,
                                before.version());
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        UUID eventId = ids.newId();
        String eventType = use ? "USE_STATUS" : "TECH_STATUS";
        var attributes =
                Map.of("oldStatus", old, "newStatus", request.status(), "reason", request.reason());
        jdbc.update(
                "insert into asset.equipment_event(id,created_at,created_by,equipment_id,location_id,event_type,occurred_at,title,description,attrs,operator_id,operator_name) values(?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?)",
                eventId,
                at,
                actor,
                id,
                before.locationId(),
                eventType,
                at,
                use ? "手工调整使用状态" : "手工评定技术状况",
                request.reason(),
                mapper.writeValueAsString(attributes),
                actor,
                operator);
        var event = event(eventId, id);
        var after = recheck(locked, request, use, original, at);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        use ? "asset.equipment.set-use-status" : "asset.equipment.set-tech-status",
                        "asset",
                        "EQUIPMENT",
                        id,
                        actor,
                        operator,
                        use ? "手工调整使用状态" : "手工评定技术状况",
                        attributes));
        after = recheck(locked, request, use, original, at);
        if (!event.equals(event(eventId, id)))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        var result = after.withActions(actions.actions(actor, after));
        recheck(locked, request, use, original, at);
        if (!event.equals(event(eventId, id)))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        EquipmentCommandReceipts.beforeCommit(
                jdbc, mapper, id, eventId, () -> recheck(locked, request, use, original, at));
        // 规格：B01第7节/Q-545；与设备、履历及审计同事务，时间与原写入一致。
        events.publishEvent(
                use
                        ? new EquipmentUseStatusChanged(id, old, request.status(), at)
                        : new EquipmentTechStatusChanged(id, old, request.status(), at));
        return result;
    }

    private EquipmentRef recheck(
            EquipmentStatusWriteGuard.LockedEquipment locked,
            EquipmentStatusChangeRequest request,
            boolean use,
            ObjectNode original,
            OffsetDateTime at) {
        var current = guard.lock(locked.equipment().id(), locked.equipment().version() + 1);
        if (!locked.actorId().equals(current.actorId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var expected =
                locked.equipment()
                        .withStatuses(
                                use ? request.status() : locked.equipment().useStatus(),
                                use ? locked.equipment().techStatus() : request.status(),
                                locked.equipment().version() + 1);
        if (!expected.equals(current.equipment()) || !original.equals(preserved(expected.id())))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        var receipt =
                jdbc.queryForMap(
                        "select updated_at,updated_by from asset.equipment where id=?",
                        expected.id());
        if (!locked.actorId().equals(receipt.get("updated_by"))
                || !at.toInstant()
                        .equals(((java.sql.Timestamp) receipt.get("updated_at")).toInstant()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        return current.equipment();
    }

    private ObjectNode preserved(UUID id) {
        var row =
                (ObjectNode)
                        mapper.readTree(
                                jdbc.queryForObject(
                                        "select to_jsonb(e) from asset.equipment e where id=?",
                                        String.class,
                                        id));
        row.remove(
                List.of(
                        "use_status",
                        "tech_status",
                        "version",
                        "updated_at",
                        "updated_by",
                        "sync_seq"));
        return row;
    }

    private EquipmentEventRef event(UUID eventId, UUID id) {
        var rows =
                jdbc.query(
                        "select * from asset.equipment_event where id=? and equipment_id=?",
                        (rs, n) -> EquipmentEventRows.read(rs, mapper),
                        eventId,
                        id);
        if (rows.size() != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return rows.getFirst();
    }
}
