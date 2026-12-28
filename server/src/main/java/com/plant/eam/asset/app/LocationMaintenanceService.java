package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.*;
import com.plant.eam.asset.spi.LocationUsageGuard;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgUnitReferenceApi;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Q-433：全部位置写入使用同一事务表锁；不创建业务占用默认提供方。 */
@Service
@Transactional
@NoDataScope(reason = "JDBC命令显式校验可信身份、实时权限及旧新对象范围；内部完整树只用于计算")
public class LocationMaintenanceService {
    private static final int MAX_REASON_LENGTH = 300; // B01历史reason容量。
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final OrgUnitReferenceApi org;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;
    private final ApplicationEventPublisher events;
    private final List<LocationUsageGuard> usage;

    public LocationMaintenanceService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            OrgUnitReferenceApi org,
            AuditApi audit,
            Clock clock,
            Ids ids,
            ApplicationEventPublisher events,
            List<LocationUsageGuard> usage) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.org = org;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
        this.events = events;
        this.usage = List.copyOf(usage);
    }

    public UUID create(LocationCreateRequest request) {
        return createPlanned(request, ids.newId());
    }

    UUID createPlanned(LocationCreateRequest request, UUID id) {
        var actor = lock();
        var rows = rows();
        var type = type(request.nodeType());
        if (request.parentId() != null) {
            var parent = find(rows, request.parentId());
            require(scope(actor, true), parent);
            active(parent);
        }
        validate(
                type,
                request.parentId(),
                request.relationType(),
                request.tagNo(),
                request.tagSource(),
                request.supplementBasis(),
                rows);
        var node =
                new Row(
                        id,
                        request.parentId(),
                        type,
                        request.ownerOrgId(),
                        null,
                        null,
                        null,
                        "ACTIVE",
                        0);
        var added = new ArrayList<>(rows);
        added.add(node);
        var calculated = calculate(added);
        var computed = calculated.get(id);
        require(scope(actor, true), id, computed.effectiveOwnerOrgId());
        groupAllowed(request.positionGroupId(), computed.unitId(), type, actor, true);
        ownerActive(computed.effectiveOwnerOrgId());
        permission(actor);
        // Q-437：组织锁可能等待；不得沿用等待前的数据范围授权。
        var finalScope = scope(actor, true);
        if (request.parentId() != null) require(finalScope, find(rows, request.parentId()));
        require(finalScope, id, computed.effectiveOwnerOrgId());
        groupAllowed(request.positionGroupId(), computed.unitId(), type, actor, true);
        var now = OffsetDateTime.now(clock);
        write(
                () ->
                        jdbc.update(
                                "insert into asset.location(id,parent_id,path,depth,node_type,code,name,tag_no,main_item_no,relation_type,owner_org_id,effective_owner_org_id,unit_id,position_group_id,inspection_point,tag_source,supplement_basis,description,sort,created_by,created_at,version) values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)",
                                id,
                                request.parentId(),
                                computed.path(),
                                computed.depth(),
                                type.name(),
                                request.code(),
                                request.name(),
                                request.tagNo(),
                                request.mainItemNo(),
                                request.relationType(),
                                request.ownerOrgId(),
                                computed.effectiveOwnerOrgId(),
                                computed.unitId(),
                                request.positionGroupId(),
                                request.inspectionPoint(),
                                request.tagSource(),
                                request.supplementBasis(),
                                request.description(),
                                request.sort(),
                                actor.userId(),
                                now));
        log(actor, id, "create", "新增位置");
        return id;
    }

    public void update(UUID id, LocationUpdateRequest request) {
        var actor = lock();
        var rows = rows();
        var row = find(rows, id);
        require(scope(actor, true), row);
        version(row, request.version());
        active(row);
        validate(
                row.type(),
                row.parent(),
                request.relationType(),
                request.tagNo(),
                request.tagSource(),
                request.supplementBasis(),
                rows);
        groupAllowed(request.positionGroupId(), row.unit(), row.type(), actor, true);
        permission(actor);
        require(scope(actor, true), row);
        write(
                () ->
                        jdbc.update(
                                "update asset.location set name=?,tag_no=?,main_item_no=?,relation_type=?,position_group_id=?,inspection_point=?,tag_source=?,supplement_basis=?,description=?,sort=?,updated_by=?,updated_at=?,version=version+1 where id=? and version=?",
                                request.name(),
                                request.tagNo(),
                                request.mainItemNo(),
                                request.relationType(),
                                request.positionGroupId(),
                                request.inspectionPoint(),
                                request.tagSource(),
                                request.supplementBasis(),
                                request.description(),
                                request.sort(),
                                actor.userId(),
                                OffsetDateTime.now(clock),
                                id,
                                request.version()));
        log(actor, id, "update", "维护位置");
    }

    public void move(UUID id, int version, UUID parent, String reason) {
        reason(reason);
        var actor = lock();
        var rows = rows();
        var target = find(rows, id);
        active(target);
        version(target, version);
        var before = calculate(rows);
        String oldPath = before.get(id).path();
        var affected =
                rows.stream().filter(r -> before.get(r.id()).path().startsWith(oldPath)).toList();
        if (parent != null) {
            var destination = find(rows, parent);
            require(scope(actor, true), destination);
            active(destination);
        }
        if (Objects.equals(target.parent(), parent)) {
            for (var row : affected) require(scope(actor, true), row);
            return;
        }
        if (target.type() == LocationNodeType.SUB_TAG
                && (parent == null || find(rows, parent).type() != LocationNodeType.TAG))
            throw invalid();
        var next =
                rows.stream()
                        .map(
                                r ->
                                        r.id().equals(id)
                                                ? new Row(
                                                        r.id(),
                                                        parent,
                                                        r.type(),
                                                        r.owner(),
                                                        r.effective(),
                                                        r.unit(),
                                                        r.group(),
                                                        r.status(),
                                                        r.version())
                                                : r)
                        .toList();
        var after = calculate(next);
        var scope = scope(actor, true);
        for (var row : affected) {
            require(scope, row);
            require(scope, row.id(), before.get(row.id()).effectiveOwnerOrgId());
            require(scope, row.id(), after.get(row.id()).effectiveOwnerOrgId());
            groupAllowed(row.group(), after.get(row.id()).unitId(), row.type(), actor, true);
        }
        permission(actor);
        scope = scope(actor, true);
        for (var row : affected) {
            require(scope, row);
            require(scope, row.id(), after.get(row.id()).effectiveOwnerOrgId());
        }
        affected.stream()
                .filter(row -> "ACTIVE".equals(row.status()))
                .map(row -> after.get(row.id()).effectiveOwnerOrgId())
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .forEach(this::ownerActive);
        // Q-437：所有组织锁取得后复核完整子树旧/新范围与组范围。
        permission(actor);
        scope = scope(actor, true);
        if (parent != null) require(scope, find(rows, parent));
        for (var row : affected) {
            require(scope, row);
            require(scope, row.id(), before.get(row.id()).effectiveOwnerOrgId());
            require(scope, row.id(), after.get(row.id()).effectiveOwnerOrgId());
            groupAllowed(row.group(), after.get(row.id()).unitId(), row.type(), actor, true);
        }
        var now = OffsetDateTime.now(clock);
        int changedOwners = 0;
        for (var row : affected) {
            var result = after.get(row.id());
            if (!Objects.equals(row.effective(), result.effectiveOwnerOrgId())) changedOwners++;
            int changed =
                    jdbc.update(
                            "update asset.location set parent_id=?,path=?,depth=?,unit_id=?,effective_owner_org_id=?,updated_by=?,updated_at=?,version=version+1 where id=? and version=?",
                            row.id().equals(id) ? parent : row.parent(),
                            result.path(),
                            result.depth(),
                            result.unitId(),
                            result.effectiveOwnerOrgId(),
                            actor.userId(),
                            now,
                            row.id(),
                            row.version());
            if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        var installedLocations = affected.stream().map(Row::id).toList();
        LocationInstalledEquipmentSynchronization.refresh(
                        jdbc, installedLocations, actor.userId(), now)
                .forEach(
                        equipmentId ->
                                events.publishEvent(
                                        new EquipmentSearchIndexer.Changed(equipmentId)));
        if (changedOwners > 0) {
            jdbc.update(
                    "insert into asset.location_owner_hist(location_id,old_owner_org_id,new_owner_org_id,affected_count,reason,changed_by,changed_at) values(?,?,?,?,?,?,?)",
                    id,
                    target.owner(),
                    target.owner(),
                    changedOwners
                            - (Objects.equals(
                                            target.effective(), after.get(id).effectiveOwnerOrgId())
                                    ? 0
                                    : 1),
                    reason,
                    actor.userId(),
                    now);
            events.publishEvent(
                    new LocationOwnerChanged(
                            id,
                            target.owner(),
                            target.owner(),
                            changedOwners
                                    - (Objects.equals(
                                                    target.effective(),
                                                    after.get(id).effectiveOwnerOrgId())
                                            ? 0
                                            : 1),
                            now));
        }
        log(actor, id, "move", reason);
        permission(actor);
        var finalMoveScope = scope(actor, true);
        for (var row : affected) {
            require(finalMoveScope, row);
            require(finalMoveScope, row.id(), after.get(row.id()).effectiveOwnerOrgId());
        }
        LocationInstalledEquipmentSynchronization.verify(jdbc, installedLocations);
    }

    public void status(UUID id, int version, boolean enable, String reason) {
        reason(reason);
        var actor = lock();
        var rows = rows();
        var target = find(rows, id);
        require(scope(actor, true), target);
        version(target, version);
        if (enable == "ACTIVE".equals(target.status())) throw invalid();
        if (enable && target.parent() != null) {
            var parent = find(rows, target.parent());
            require(scope(actor, true), parent);
            active(parent);
        }
        if (!enable) {
            if (rows.stream().anyMatch(r -> id.equals(r.parent()) && "ACTIVE".equals(r.status())))
                throw invalid();
            if (LocationEquipmentOccupancy.installed(jdbc, id)
                    || usage.isEmpty()
                    || usage.stream().anyMatch(provider -> !provider.canDisable(id))
                    || LocationEquipmentOccupancy.installed(jdbc, id))
                throw new BizException(AssetErrors.LOCATION_USAGE_UNAVAILABLE);
        }
        permission(actor);
        require(scope(actor, true), target);
        if (enable) ownerActive(target.effective());
        // Q-437：重新启用等待组织锁后再查授权，拒绝时不更新版本或审计。
        permission(actor);
        var finalScope = scope(actor, true);
        require(finalScope, target);
        if (enable && target.parent() != null) require(finalScope, find(rows, target.parent()));
        if (!enable && LocationEquipmentOccupancy.installed(jdbc, id))
            throw new BizException(AssetErrors.LOCATION_USAGE_UNAVAILABLE);
        write(
                () ->
                        jdbc.update(
                                "update asset.location set status=?,updated_by=?,updated_at=?,version=version+1 where id=? and version=?",
                                enable ? "ACTIVE" : "DISABLED",
                                actor.userId(),
                                OffsetDateTime.now(clock),
                                id,
                                version));
        log(actor, id, enable ? "enable" : "disable", reason);
        if (!enable) {
            if (LocationEquipmentOccupancy.installed(jdbc, id))
                throw new BizException(AssetErrors.LOCATION_USAGE_UNAVAILABLE);
            permission(actor);
            require(scope(actor, true), target);
        }
    }

    @Transactional(readOnly = true)
    public PositionGroupRef group(UUID id) {
        var actor = actor();
        view(actor);
        var result = rawGroup(id);
        groupScope(result, actor, false);
        return result;
    }

    @Transactional(readOnly = true)
    public List<PositionGroupRef> groups() {
        var actor = actor();
        view(actor);
        var filter = scope(actor, false);
        String orgs =
                filter.orgIds().stream()
                        .map(UUID::toString)
                        .sorted()
                        .collect(java.util.stream.Collectors.joining(",", "{", "}"));
        return jdbc.query(
                "select g.* from asset.position_group g left join asset.location l on l.id=g.unit_id where (? or l.effective_owner_org_id=any(?::uuid[])) order by g.code,g.id",
                (rs, i) ->
                        new PositionGroupRef(
                                rs.getObject("id", UUID.class),
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getObject("unit_id", UUID.class),
                                rs.getInt("max_parallel_maint"),
                                rs.getString("remark"),
                                rs.getInt("version")),
                filter.allOrganizations(),
                orgs);
    }

    public UUID createGroup(PositionGroupRequest request) {
        var actor = lock();
        groupUnit(request.unitId(), actor, true);
        UUID id = ids.newId();
        var now = OffsetDateTime.now(clock);
        write(
                () ->
                        jdbc.update(
                                "insert into asset.position_group(id,code,name,unit_id,remark,created_by,created_at,version) values(?,?,?,?,?,?,?,0)",
                                id,
                                request.code(),
                                request.name(),
                                request.unitId(),
                                request.remark(),
                                actor.userId(),
                                now));
        if (request.maxParallelMaint() != null)
            jdbc.update(
                    "update asset.position_group set max_parallel_maint=? where id=?",
                    request.maxParallelMaint(),
                    id);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.position-group.create",
                        "asset",
                        null,
                        id,
                        actor.userId(),
                        actor.getUsername(),
                        "新增主备位号组",
                        null));
        return id;
    }

    public void updateGroup(UUID id, PositionGroupRequest request) {
        var actor = lock();
        var current = rawGroup(id);
        groupScope(current, actor, true);
        if (request.version() == null || current.version() != request.version())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (!current.code().equals(request.code()))
            throw new BizException(CommonErrors.BAD_REQUEST);
        groupUnit(request.unitId(), actor, true);
        for (var row : rows().stream().filter(r -> id.equals(r.group())).toList()) {
            require(scope(actor, true), row);
            if (request.unitId() != null && !request.unitId().equals(row.unit())) throw invalid();
        }
        permission(actor);
        jdbc.update(
                "update asset.position_group set name=?,unit_id=?,max_parallel_maint=?,remark=?,updated_by=?,updated_at=?,version=version+1 where id=? and version=?",
                request.name(),
                request.unitId(),
                request.maxParallelMaint() == null
                        ? current.maxParallelMaint()
                        : request.maxParallelMaint(),
                request.remark(),
                actor.userId(),
                OffsetDateTime.now(clock),
                id,
                request.version());
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.position-group.update",
                        "asset",
                        null,
                        id,
                        actor.userId(),
                        actor.getUsername(),
                        "维护主备位号组",
                        null));
    }

    private void groupAllowed(
            UUID id, UUID unit, LocationNodeType type, UserPrincipal actor, boolean write) {
        if (id == null) return;
        var group = rawGroup(id);
        groupScope(group, actor, write);
        if ((type != LocationNodeType.TAG && type != LocationNodeType.SUB_TAG)
                || (group.unitId() != null && !group.unitId().equals(unit))) throw invalid();
    }

    private PositionGroupRef rawGroup(UUID id) {
        return jdbc
                .query(
                        "select * from asset.position_group where id=?",
                        (rs, i) ->
                                new PositionGroupRef(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("code"),
                                        rs.getString("name"),
                                        rs.getObject("unit_id", UUID.class),
                                        rs.getInt("max_parallel_maint"),
                                        rs.getString("remark"),
                                        rs.getInt("version")),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
    }

    private void groupScope(PositionGroupRef group, UserPrincipal actor, boolean write) {
        if (group.unitId() == null) require(scope(actor, write), group.id(), null);
        else require(scope(actor, write), find(rows(), group.unitId()));
    }

    private void groupUnit(UUID unit, UserPrincipal actor, boolean write) {
        if (unit == null) {
            require(scope(actor, write), null, null);
            return;
        }
        var row = find(rows(), unit);
        require(scope(actor, write), row);
        active(row);
        if (row.type() != LocationNodeType.UNIT) throw invalid();
    }

    private void validate(
            LocationNodeType type,
            UUID parent,
            String relation,
            String tag,
            String source,
            String basis,
            List<Row> rows) {
        LocationTagPolicy.validate(type, tag, source, basis);
        if (type == LocationNodeType.SUB_TAG
                && (parent == null
                        || find(rows, parent).type() != LocationNodeType.TAG
                        || !Set.of("DRIVER", "AUXILIARY", "ATTACHED")
                                .contains(relation == null ? "" : relation)))
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        if (type != LocationNodeType.SUB_TAG && relation != null)
            throw new BizException(CommonErrors.VALIDATION_FAILED);
    }

    private void ownerActive(UUID owner) {
        if (owner != null && !org.lockActive(owner))
            throw new BizException(CommonErrors.VALIDATION_FAILED);
    }

    private LocationNodeType type(String type) {
        try {
            return LocationNodeType.valueOf(type);
        } catch (RuntimeException e) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
    }

    private Map<UUID, LocationTreeCalculator.Computed> calculate(List<Row> rows) {
        return LocationTreeCalculator.calculate(
                rows.stream()
                        .map(
                                r ->
                                        new LocationTreeCalculator.Node(
                                                r.id(), r.parent(), r.type(), r.owner()))
                        .toList());
    }

    private List<Row> rows() {
        return jdbc.query(
                "select id,parent_id,node_type,owner_org_id,effective_owner_org_id,unit_id,position_group_id,status,version from asset.location",
                (rs, i) ->
                        new Row(
                                rs.getObject("id", UUID.class),
                                rs.getObject("parent_id", UUID.class),
                                type(rs.getString("node_type")),
                                rs.getObject("owner_org_id", UUID.class),
                                rs.getObject("effective_owner_org_id", UUID.class),
                                rs.getObject("unit_id", UUID.class),
                                rs.getObject("position_group_id", UUID.class),
                                rs.getString("status"),
                                rs.getInt("version")));
    }

    private Row find(List<Row> rows, UUID id) {
        return rows.stream()
                .filter(r -> r.id().equals(id))
                .findFirst()
                .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
    }

    private void active(Row row) {
        if (!"ACTIVE".equals(row.status())) throw invalid();
    }

    private void version(Row row, int version) {
        if (row.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
    }

    private void reason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > MAX_REASON_LENGTH)
            throw new BizException(CommonErrors.BAD_REQUEST);
    }

    private void require(ScopeFilter filter, Row row) {
        require(filter, row.id(), row.effective());
    }

    private void require(ScopeFilter filter, UUID id, UUID owner) {
        if (!filter.includesDocument(
                id,
                new DocumentScope(
                        owner == null ? Set.of() : Set.of(owner), null, null, true, false, false),
                true)) throw new BizException(CommonErrors.NOT_FOUND);
    }

    private ScopeFilter scope(UserPrincipal actor, boolean write) {
        var f = scopes.scopeOf(actor.userId(), "ASSET_LOCATION", write);
        if (f == null
                || !actor.userId().equals(f.userId())
                || !"ASSET_LOCATION".equals(f.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return f;
    }

    private UserPrincipal lock() {
        var actor = actor();
        permission(actor);
        jdbc.execute("lock table asset.location in share row exclusive mode");
        jdbc.execute("lock table asset.position_group in share row exclusive mode");
        permission(actor);
        return actor;
    }

    private UserPrincipal actor() {
        var a = SecurityContextHolder.getContext().getAuthentication();
        if (a == null
                || !a.isAuthenticated()
                || !(a.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }

    private void permission(UserPrincipal actor) {
        if (!permissions.has(actor.userId(), "asset:location:edit"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void view(UserPrincipal actor) {
        if (!permissions.has(actor.userId(), "asset:location:view"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void log(UserPrincipal actor, UUID id, String action, String reason) {
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.location." + action,
                        "asset",
                        "ASSET_LOCATION",
                        id,
                        actor.userId(),
                        actor.getUsername(),
                        "维护位置",
                        Map.of("reason", reason)));
    }

    private void write(Runnable action) {
        try {
            action.run();
        } catch (DataIntegrityViolationException e) {
            if (e.getRootCause() instanceof java.sql.SQLException sql
                    && "23505".equals(sql.getSQLState()))
                throw new BizException(AssetErrors.LOCATION_DUPLICATE);
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
    }

    private BizException invalid() {
        return new BizException(AssetErrors.LOCATION_ACTION_INVALID);
    }

    private record Row(
            UUID id,
            UUID parent,
            LocationNodeType type,
            UUID owner,
            UUID effective,
            UUID unit,
            UUID group,
            String status,
            int version) {}
}
