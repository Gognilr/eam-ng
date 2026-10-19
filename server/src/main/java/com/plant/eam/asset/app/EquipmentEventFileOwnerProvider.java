package com.plant.eam.asset.app;

import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@NoDataScope(reason = "Q-518/531：自有事件id反查父设备，view/父READ纯探测；record/父WRITE锁后锁事件并复核归属，不读写file表")
public class EquipmentEventFileOwnerProvider implements BusinessFileOwnerProvider {
    private final JdbcTemplate jdbc;
    private final EquipmentFileOwnerProvider equipment;
    private final EquipmentStatusWriteGuard guard;
    private final PermissionApi permissions;

    public EquipmentEventFileOwnerProvider(
            JdbcTemplate jdbc,
            EquipmentFileOwnerProvider equipment,
            EquipmentStatusWriteGuard guard,
            PermissionApi permissions) {
        this.jdbc = jdbc;
        this.equipment = equipment;
        this.guard = guard;
        this.permissions = permissions;
    }

    @Override
    public String docType() {
        return "EQUIPMENT_EVENT";
    }

    @Override
    public boolean canRead(UUID actor, UUID id) {
        if (id == null || !equipment.readableActor(actor)) return false;
        var parent = parent(id);
        if (parent.isEmpty() || !equipment.canRead(actor, parent.get())) return false;
        return parent.equals(parent(id)) && equipment.canRead(actor, parent.get());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requireWrite(UUID actor, UUID id) {
        writer(actor);
        UUID parentId = parent(id).orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        var before = guard.lockForRecord(parentId);
        writer(actor);
        var locked = event(id, parentId, true);
        if (!"CUSTOM".equals(locked.type()) || locked.voided())
            throw new BizException(AssetErrors.EQUIPMENT_EVENT_ACTION_INVALID);
        var after = guard.lockForRecord(parentId);
        writer(actor);
        if (!actor.equals(before.actorId())
                || !actor.equals(after.actorId())
                || !before.equipment().equals(after.equipment())
                || !locked.equals(event(id, parentId, false)))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        writer(actor);
        return actor;
    }

    private Optional<UUID> parent(UUID id) {
        if (id == null) return Optional.empty();
        var rows =
                jdbc.queryForList(
                        "select equipment_id from asset.equipment_event where id=?",
                        UUID.class,
                        id);
        return rows.size() == 1 ? Optional.ofNullable(rows.getFirst()) : Optional.empty();
    }

    private Event event(UUID id, UUID parentId, boolean lock) {
        var rows =
                jdbc.query(
                        lock
                                ? "select event_type,voided,version from asset.equipment_event where id=? and equipment_id=? for share"
                                : "select event_type,voided,version from asset.equipment_event where id=? and equipment_id=?",
                        (rs, n) -> new Event(rs.getString(1), rs.getBoolean(2), rs.getInt(3)),
                        id,
                        parentId);
        if (rows.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        return rows.getFirst();
    }

    private void writer(UUID actor) {
        EquipmentFileOwnerProvider.requireActor(actor);
        if (!permissions.has(actor, "asset:equipment:record"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        EquipmentFileOwnerProvider.requireActor(actor);
    }

    private record Event(String type, boolean voided, int version) {}
}
