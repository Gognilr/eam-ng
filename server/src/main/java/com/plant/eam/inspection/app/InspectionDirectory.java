package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.CheckRules;
import com.plant.eam.org.api.*;
import java.time.*;
import java.util.*;
import java.util.function.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;

@Component
@NoDataScope(reason = "列表只枚举当前属地授权中的键，再验所有关联对象；明细和变更走 DocScopeApi 及实时资产、组织范围")
class InspectionDirectory {
    private static final int MAX_PAGE_SIZE = 500;

    final InspectionAccess access;
    final JdbcTemplate db;
    private final OrgUnitVisibleReferenceApi orgLocks;
    private final OrgQueryApi organizations;
    private final LocationApi locations;

    InspectionDirectory(
            InspectionAccess access,
            JdbcTemplate db,
            OrgUnitVisibleReferenceApi orgLocks,
            OrgQueryApi organizations,
            LocationApi locations) {
        this.access = access;
        this.db = db;
        this.orgLocks = orgLocks;
        this.organizations = organizations;
        this.locations = locations;
    }

    OrgUnitRef org(UUID id, boolean lock, boolean team) {
        access.require("sys:org:view");
        access.checker.requireRead("ORG_UNIT", id);
        if (lock && !id.equals(orgLocks.lockActiveVisible(id))) throw missing();
        var org = organizations.unit(id);
        if (!id.equals(org.id())) throw missing();
        if (lock && (!"ACTIVE".equals(org.status()) || team && !"TEAM".equals(org.typeCode())))
            throw CheckRules.invalid();
        return org;
    }

    LocationRef location(UUID id, boolean lock) {
        var row = lock ? access.locks.lockLocation(id) : locations.get(id);
        if (lock && (!"ACTIVE".equals(row.status()) || row.effectiveOwnerOrgId() == null))
            throw CheckRules.invalid();
        return row;
    }

    void check(String type, UUID id, boolean write) {
        access.checker.requireRead(type, id);
        if (write) access.checker.requireWrite(type, id);
    }

    boolean writable(String type, UUID owner) {
        return access.scope(type, true).includes(owner);
    }

    void lock(String type, UUID id) {
        check(type, id, true);
        switch (type) {
            case POINT ->
                    db.queryForObject(
                            "select id from inspection.checkpoint where id=? for update",
                            UUID.class,
                            id);
            case ROUTE ->
                    db.queryForObject(
                            "select id from inspection.route where id=? for update",
                            UUID.class,
                            id);
            case GROUP ->
                    db.queryForObject(
                            "select id from inspection.obj_group where id=? for update",
                            UUID.class,
                            id);
            default -> throw bad();
        }
        check(type, id, true);
    }

    boolean visiblePoint(UUID id) {
        if (!access.checker.canRead(POINT, id)) return false;
        var locations =
                db.query(
                        "select location_id,owner_org_id from inspection.checkpoint where id=?",
                        (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getObject(2, UUID.class)),
                        id);
        for (var ref : locations)
            if (access.checker.canRead("ASSET_LOCATION", ref.getKey())
                    && ref.getValue().equals(location(ref.getKey(), false).effectiveOwnerOrgId()))
                return true;
        return false;
    }

    boolean visible(String type, UUID id) {
        if (POINT.equals(type)) return visiblePoint(id);
        if (!access.checker.canRead(type, id)) return false;
        boolean route = ROUTE.equals(type);
        var orgs =
                route
                        ? db.queryForList(
                                """
                                select unnest(array[owner_org_id,team_org_id]) from inspection.route where id=?""",
                                UUID.class,
                                id)
                        : db.queryForList(
                                "select owner_org_id from inspection.obj_group where id=?",
                                UUID.class,
                                id);
        if (orgs.isEmpty() || !orgs.stream().allMatch(o -> access.checker.canRead("ORG_UNIT", o)))
            return false;
        var points =
                route
                        ? db.queryForList(
                                """
                                select p.checkpoint_id from inspection.route_point p join inspection.route r
                                on r.id=p.route_id and p.route_version=r.version where r.id=?
                                """,
                                UUID.class,
                                id)
                        : db.queryForList(
                                """
                                select checkpoint_id from inspection.obj_group where id=? and checkpoint_id is not null""",
                                UUID.class,
                                id);
        if (!points.stream().allMatch(this::visiblePoint)) return false;
        var equipment =
                route
                        ? db.queryForList(
                                """
                                select e.equipment_id from inspection.route_point_equipment e
                                join inspection.route_point p on p.id=e.route_point_id join inspection.route r
                                on r.id=p.route_id and p.route_version=r.version where r.id=?
                                """,
                                UUID.class,
                                id)
                        : db.queryForList(
                                """
                                select e.equipment_id from inspection.obj_group_equipment e join inspection.obj_group g
                                on g.id=e.group_id and e.group_version=g.version where g.id=?
                                """,
                                UUID.class,
                                id);
        return equipment.stream().allMatch(e -> access.checker.canRead(EQUIP, e));
    }

    <T> PageResult<T> list(
            String type,
            boolean mobile,
            String q,
            Boolean enabled,
            int page,
            int size,
            Function<UUID, T> get) {
        return list(type, mobile, q, enabled, page, size, get, ROUTES);
    }

    <T> PageResult<T> list(
            String type,
            boolean mobile,
            String q,
            Boolean enabled,
            int page,
            int size,
            Function<UUID, T> get,
            String permission) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) throw bad();
        var p = mobile ? access.mobile() : access.require(permission);
        var scope = access.scope(type, mobile);
        var ids =
                switch (type) {
                    case POINT ->
                            db.queryForList(
                                    """
                                    select id from inspection.checkpoint where (? or owner_org_id=any(cast(? as uuid[])))
                                      and (cast(? as boolean) is null or enabled=?) and position(lower(?) in lower(code||' '||name))>0
                                      order by code,id
                                    """,
                                    UUID.class,
                                    scope.allOrganizations(),
                                    array(scope),
                                    enabled,
                                    enabled,
                                    Objects.toString(q, ""));
                    case ROUTE ->
                            db.queryForList(
                                    """
                                    select id from inspection.route where (? or owner_org_id=any(cast(? as uuid[])))
                                      and (cast(? as boolean) is null or enabled=?) and position(lower(?) in lower(code||' '||name))>0
                                      order by code,id
                                    """,
                                    UUID.class,
                                    scope.allOrganizations(),
                                    array(scope),
                                    enabled,
                                    enabled,
                                    Objects.toString(q, ""));
                    case GROUP ->
                            db.queryForList(
                                    """
                                    select id from inspection.obj_group where (? or owner_org_id=any(cast(? as uuid[])))
                                      and (cast(? as boolean) is null or enabled=?) and position(lower(?) in lower(code||' '||name))>0
                                      order by code,id
                                    """,
                                    UUID.class,
                                    scope.allOrganizations(),
                                    array(scope),
                                    enabled,
                                    enabled,
                                    Objects.toString(q, ""));
                    default -> throw bad();
                };
        var filtered = ids.stream().filter(id -> visible(type, id)).toList();
        var results =
                filtered.stream().skip(((long) page - 1) * size).limit(size).map(get).toList();
        if (!(mobile ? access.mobile() : access.require(permission)).equals(p)
                || !new HashSet<>(scope.grants())
                        .equals(new HashSet<>(access.scope(type, mobile).grants())))
            throw missing();
        return new PageResult<>(results, filtered.size(), page, size);
    }

    private String array(ScopeFilter scope) {
        return "{" + String.join(",", scope.orgIds().stream().map(UUID::toString).toList()) + "}";
    }

    static void save(IntSupplier operation) {
        try {
            written(operation.getAsInt());
        } catch (DuplicateKeyException e) {
            throw changed();
        }
    }
}
