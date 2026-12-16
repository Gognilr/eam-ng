package com.plant.eam.asset.app;

import com.plant.eam.asset.api.LocationOwnerChanged;
import com.plant.eam.asset.domain.LocationNodeType;
import com.plant.eam.asset.domain.LocationTreeCalculator;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.common.security.ScopeFilter;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.OrgUnitReferenceApi;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** B01 3.1/Q-431：内部完整树只用于计算；每个旧/新对象范围均须通过。 */
@Service
@com.plant.eam.common.security.NoDataScope(reason = "UserScopeApi实时校验目标/完整子树旧新范围；内部完整树仅计算，不供用户查询")
public class LocationOwnerService {
    private static final String DOC_TYPE = "ASSET_LOCATION";
    private static final String OWNER_PERMISSION = "asset:location:owner";
    // B01 location_owner_hist.reason列长度，属于技术容量。
    private static final int MAX_REASON_LENGTH = 300;
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final OrgQueryApi organizations;
    private final OrgUnitReferenceApi references;
    private final AuditApi audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public LocationOwnerService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            OrgQueryApi organizations,
            OrgUnitReferenceApi references,
            AuditApi audit,
            ApplicationEventPublisher events,
            Clock clock) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.organizations = organizations;
        this.references = references;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public int setOwner(UUID id, int version, UUID newOwner, String reason) {
        UserPrincipal actor = actor();
        permission(actor);
        if (id == null
                || reason == null
                || reason.isBlank()
                || reason.length() > MAX_REASON_LENGTH) {
            throw new BizException(CommonErrors.BAD_REQUEST);
        }
        // 固定SQL；事务表锁覆盖其他位置写入，等待结束后重读授权与版本。
        jdbc.execute("lock table asset.location in share row exclusive mode");
        permission(actor);
        ScopeFilter scope = writeScope(actor);
        List<Row> rows =
                jdbc.query(
                        "select id,parent_id,node_type,owner_org_id,effective_owner_org_id,version,status from asset.location",
                        (rs, index) ->
                                new Row(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("parent_id", UUID.class),
                                        LocationNodeType.valueOf(rs.getString("node_type")),
                                        rs.getObject("owner_org_id", UUID.class),
                                        rs.getObject("effective_owner_org_id", UUID.class),
                                        rs.getInt("version"),
                                        rs.getString("status")));
        Row target =
                rows.stream()
                        .filter(row -> row.id().equals(id))
                        .findFirst()
                        .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
        Map<UUID, LocationTreeCalculator.Computed> before =
                LocationTreeCalculator.calculate(nodes(rows, null, null));
        String path = before.get(id).path();
        List<Row> affected =
                rows.stream().filter(row -> before.get(row.id()).path().startsWith(path)).toList();
        Map<UUID, LocationTreeCalculator.Computed> after =
                LocationTreeCalculator.calculate(nodes(rows, id, newOwner));
        checkScope(scope, affected, before, after);
        String status =
                jdbc.queryForObject(
                        "select status from asset.location where id=?", String.class, id);
        if (!"ACTIVE".equals(status))
            throw new BizException(com.plant.eam.asset.domain.AssetErrors.LOCATION_ACTION_INVALID);
        if (target.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (Objects.equals(target.owner(), newOwner)) return 0;
        if (newOwner != null) {
            var organization = organizations.unit(newOwner);
            if (organization == null
                    || !newOwner.equals(organization.id())
                    || !"ACTIVE".equals(organization.status())) {
                throw new BizException(CommonErrors.VALIDATION_FAILED);
            }
        }
        // Q-435：权限/完整范围已校验；稳定锁序与组织停用排他锁协作。
        affected.stream()
                .filter(row -> "ACTIVE".equals(row.status()))
                .map(row -> after.get(row.id()).effectiveOwnerOrgId())
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .forEach(
                        owner -> {
                            if (!references.lockActive(owner))
                                throw new BizException(CommonErrors.VALIDATION_FAILED);
                        });
        permission(actor);
        checkScope(writeScope(actor), affected, before, after);
        OffsetDateTime changedAt = OffsetDateTime.now(clock);
        int changedChildren = 0;
        for (Row row : affected) {
            UUID effective = after.get(row.id()).effectiveOwnerOrgId();
            if (!row.id().equals(id) && Objects.equals(row.effective(), effective)) continue;
            int updated =
                    jdbc.update(
                            "update asset.location set owner_org_id=?,effective_owner_org_id=?,updated_by=?,updated_at=?,version=version+1 where id=? and version=?",
                            row.id().equals(id) ? newOwner : row.owner(),
                            effective,
                            actor.userId(),
                            changedAt,
                            row.id(),
                            row.version());
            if (updated != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
            if (!row.id().equals(id)) changedChildren++;
        }
        var installedLocations = affected.stream().map(Row::id).toList();
        LocationInstalledEquipmentSynchronization.refresh(
                        jdbc, installedLocations, actor.userId(), changedAt)
                .forEach(
                        equipmentId ->
                                events.publishEvent(
                                        new EquipmentSearchIndexer.Changed(equipmentId)));
        jdbc.update(
                "insert into asset.location_owner_hist(location_id,old_owner_org_id,new_owner_org_id,affected_count,reason,changed_by,changed_at) values(?,?,?,?,?,?,?)",
                id,
                target.owner(),
                newOwner,
                changedChildren,
                reason,
                actor.userId(),
                changedAt);
        var event =
                new LocationOwnerChanged(id, target.owner(), newOwner, changedChildren, changedAt);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "asset.location.set-owner",
                        "asset",
                        DOC_TYPE,
                        id,
                        actor.userId(),
                        actor.getUsername(),
                        "设置位置属地",
                        event));
        permission(actor);
        checkScope(writeScope(actor), affected, before, after);
        LocationInstalledEquipmentSynchronization.verify(jdbc, installedLocations);
        events.publishEvent(event);
        return changedChildren;
    }

    private List<LocationTreeCalculator.Node> nodes(List<Row> rows, UUID target, UUID owner) {
        return rows.stream()
                .map(
                        row ->
                                new LocationTreeCalculator.Node(
                                        row.id(),
                                        row.parent(),
                                        row.type(),
                                        row.id().equals(target) ? owner : row.owner()))
                .toList();
    }

    private void checkScope(
            ScopeFilter scope,
            List<Row> affected,
            Map<UUID, LocationTreeCalculator.Computed> before,
            Map<UUID, LocationTreeCalculator.Computed> after) {
        for (Row row : affected) {
            // 持久化值和完整计算值都验，防止异常冗余属地成为范围旁路。
            if (!includes(scope, row.id(), row.effective())
                    || !includes(scope, row.id(), before.get(row.id()).effectiveOwnerOrgId())
                    || !includes(scope, row.id(), after.get(row.id()).effectiveOwnerOrgId())) {
                throw new BizException(CommonErrors.NOT_FOUND);
            }
        }
    }

    private boolean includes(ScopeFilter scope, UUID id, UUID owner) {
        return scope.includesDocument(
                id,
                new DocumentScope(
                        owner == null ? Set.of() : Set.of(owner), null, null, true, false, false),
                true);
    }

    private ScopeFilter writeScope(UserPrincipal actor) {
        ScopeFilter scope = scopes.scopeOf(actor.userId(), DOC_TYPE, true);
        if (scope == null
                || !actor.userId().equals(scope.userId())
                || !DOC_TYPE.equals(scope.docType())) {
            throw new BizException(CommonErrors.ACCESS_DENIED);
        }
        return scope;
    }

    private void permission(UserPrincipal actor) {
        if (!permissions.has(actor.userId(), OWNER_PERMISSION))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private UserPrincipal actor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal principal)
                || principal.userId() == null) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        return principal;
    }

    private record Row(
            UUID id,
            UUID parent,
            LocationNodeType type,
            UUID owner,
            UUID effective,
            int version,
            String status) {}
}
