package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.util.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "主备组经位置和设备原权限与范围逐个锁定；调度限既有引用精确匹配才返回使用状态，不开放后台列表")
class InspectionAssetService implements InspectionAssetApi {
    private final JdbcTemplate db;
    private final LocationMaintenanceService locations;
    private final AssetReferenceLockApi locks;
    private final RunEventAccess runtime;
    private final RunEventStore events;
    private final java.time.Clock clock;

    InspectionAssetService(
            JdbcTemplate db, LocationMaintenanceService locations, AssetReferenceLockApi locks,
            RunEventAccess runtime, RunEventStore events, java.time.Clock clock) {
        this.runtime=runtime;
        this.events=events;
        this.clock=clock;
        this.db = db;
        this.locations = locations;
        this.locks = locks;
    }

    public Group lockVisibleGroup(UUID id) {
        var ref = locations.group(id);
        lockHeader(id);
        var ids = members(id);
        var machines = ids.stream().map(locks::lockEquipment).toList();
        for (var m : machines) {
            var location = locks.lockLocation(m.locationId());
            if (!id.equals(location.positionGroupId()) || !"ACTIVE".equals(location.status()))
                throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        if (!ref.equals(locations.group(id)) || !members(id).equals(ids))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        return new Group(ref, machines);
    }

    public boolean groupAt(UUID id, UUID unit) {
        return !db.queryForList(
                        """
                        select id from asset.position_group where id=? and unit_id is not distinct from cast(? as uuid)
                        """,
                        UUID.class,
                        id,
                        unit)
                .isEmpty();
    }

    private void lockHeader(UUID id) {
        db.queryForList("select id from asset.position_group where id=? for share", UUID.class, id);
    }

    private List<UUID> members(UUID id) {
        return db.queryForList(
                """
                select e.id from asset.location l join asset.equipment e on e.location_id=l.id
                where l.position_group_id=? order by e.id for share of l,e
                """,
                UUID.class,
                id);
    }

    public boolean lockGroup(UUID id, int version, UUID unit, List<UUID> expected) {
        lockHeader(id);
        return groupAt(id, unit)
                && !db.queryForList(
                                "select id from asset.position_group where id=? and version=?",
                                UUID.class,
                                id,
                                version)
                        .isEmpty()
                && members(id).equals(expected);
    }

    public boolean lockLocation(UUID id, UUID owner, boolean unit) {
        return !db.queryForList(
                        """
                        select id from asset.location where id=? and effective_owner_org_id=? and status='ACTIVE'
                          and (not ? or node_type='UNIT') for share
                        """,
                        UUID.class,
                        id,
                        owner,
                        unit)
                .isEmpty();
    }

    public boolean switchReady(UUID equipment,boolean outgoing) {
        runtime.requireMobileScope(equipment);
        var access=runtime.read(equipment);
        var e=access.parent();
        var line=events.timeline(equipment);
        runtime.unchanged(access);
        return access.writable() && !line.needsReview() && outgoing==line.runningAt(clock.instant())
                && (outgoing ? "RUNNING".equals(e.useStatus()) : "STANDBY".equals(e.useStatus()) && !e.usageBlocked());
    }

    public UUID lockInstallation(UUID equipment, UUID location) {
        var rows = db.queryForList("""
                select id from asset.install_hist where equipment_id=? and location_id=? and removed_at is null for share
                """,UUID.class,equipment,location);
        if (rows.size()!=1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return rows.getFirst();
    }

    public Optional<Use> lockUse(Machine m) {
        return db
                .query(
                        """
                        select use_status,version from asset.equipment
                        where id=? and owner_org_id is not distinct from cast(? as uuid)
                          and location_id is not distinct from cast(? as uuid)
                          and unit_id is not distinct from cast(? as uuid)
                          and class_id=? and domain_code=? and specialty_code=? and equip_code=? and name=?
                          and tag_no is not distinct from cast(? as varchar) for share
                        """,
                        (r, n) -> new Use(r.getString(1), r.getInt(2)),
                        m.id(),
                        m.owner(),
                        m.location(),
                        m.unit(),
                        m.classification(),
                        m.domain(),
                        m.specialty(),
                        m.code(),
                        m.name(),
                        m.tag())
                .stream()
                .findFirst();
    }
}
