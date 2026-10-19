package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-514：record固定权限及父设备WRITE/可信身份前后复核，父与事件锁，SQL绑定事件/父id，审计后完整事件回读")
public class EquipmentEventVoidService {
    // hardcode-ok: B01履历void_reason数据库容量。
    private static final int REASON_LIMIT = 300;
    private final JdbcTemplate jdbc;
    private final EquipmentStatusWriteGuard guard;
    private final AuditApi audit;
    private final Clock clock;
    private final ObjectMapper mapper;

    public EquipmentEventVoidService(
            JdbcTemplate jdbc,
            EquipmentStatusWriteGuard guard,
            AuditApi audit,
            Clock clock,
            ObjectMapper mapper) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.guard = Objects.requireNonNull(guard);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        this.mapper = Objects.requireNonNull(mapper);
    }

    @Transactional
    public EquipmentEventRef voidEvent(
            UUID equipmentId, UUID eventId, EquipmentEventVoidRequest request) {
        var locked = guard.lockForRecord(equipmentId);
        UUID actor = locked.actorId();
        if (eventId == null) throw new BizException(CommonErrors.NOT_FOUND);
        if (request == null
                || request.version() == null
                || request.version() < 0
                || request.reason() == null
                || request.reason().isBlank()
                || request.reason().length() > REASON_LIMIT)
            throw new BizException(CommonErrors.BAD_REQUEST);
        var rows =
                jdbc.query(
                        "select * from asset.equipment_event where id=? and equipment_id=? for update",
                        (rs, n) -> EquipmentEventRows.read(rs, mapper),
                        eventId,
                        equipmentId);
        if (rows.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        var before = rows.getFirst();
        if (!eventId.equals(before.id()) || !equipmentId.equals(before.equipmentId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        recheck(locked);
        if (before.version() != request.version())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (before.voided()) throw new BizException(AssetErrors.EQUIPMENT_EVENT_ACTION_INVALID);
        OffsetDateTime at = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        int changed =
                jdbc.update(
                        "update asset.equipment_event set voided=true,void_reason=?,updated_by=?,updated_at=?,version=version+1 where id=? and equipment_id=? and version=? and voided=false",
                        request.reason(),
                        actor,
                        at,
                        eventId,
                        equipmentId,
                        request.version());
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        recheck(locked);
        var principal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.equipment.event.void",
                        "asset",
                        "EQUIPMENT",
                        equipmentId,
                        actor,
                        principal.getUsername(),
                        "作废设备履历",
                        Map.of(
                                "eventId",
                                eventId,
                                "reason",
                                request.reason(),
                                "oldVersion",
                                before.version(),
                                "newVersion",
                                before.version() + 1)));
        recheck(locked);
        var finalRows =
                jdbc.query(
                        "select * from asset.equipment_event where id=? and equipment_id=?",
                        (rs, n) -> EquipmentEventRows.read(rs, mapper),
                        eventId,
                        equipmentId);
        if (finalRows.size() != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        var after = finalRows.getFirst();
        if (after.updatedAt() == null
                || !at.toInstant().equals(after.updatedAt().toInstant())
                || !before.markedVoided(request.reason(), actor, after.updatedAt()).equals(after))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        recheck(locked);
        EquipmentCommandReceipts.beforeCommit(
                jdbc, mapper, equipmentId, eventId, () -> recheck(locked));
        return after;
    }

    private void recheck(EquipmentStatusWriteGuard.LockedEquipment expected) {
        var current = guard.lockForRecord(expected.equipment().id());
        if (!expected.actorId().equals(current.actorId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!expected.equipment().equals(current.equipment()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
    }
}
