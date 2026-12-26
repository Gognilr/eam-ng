package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.LocationUsageGuard;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@NoDataScope(reason = "JDBC列表绑定组织范围，详情/历史经UserScopeApi对象校验；不依赖Mapper注入")
public class LocationQueryService implements LocationApi {
    // 固定查询结构，授权值只作为绑定参数。
    private static final String SELECT_ONE = "select * from asset.location where id=?";
    private static final int MAX_PAGE_SIZE = 200; // 04分页接口技术上限，Q-432。
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<LocationUsageGuard> usage;

    public LocationQueryService(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<LocationUsageGuard> usage) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.usage = List.copyOf(usage);
    }

    public LocationRef get(UUID id) {
        UUID actor = actor();
        permission(actor);
        var scope = scope(actor, false);
        var row =
                jdbc.query(SELECT_ONE, this::map, id).stream()
                        .findFirst()
                        .orElseThrow(this::notFound);
        require(scope, row);
        return withActions(row, actor);
    }

    public List<LocationRef> tree(UUID parentId) {
        UUID actor = actor();
        permission(actor);
        var scope = scope(actor, false);
        if (parentId != null) get(parentId);
        String orgs =
                scope.orgIds().stream()
                        .map(UUID::toString)
                        .sorted()
                        .collect(Collectors.joining(",", "{", "}"));
        return jdbc
                .query(
                        "select * from asset.location where parent_id is not distinct from ?::uuid and (? or effective_owner_org_id = any(?::uuid[])) order by sort,code,id",
                        this::map,
                        parentId,
                        scope.allOrganizations(),
                        orgs)
                .stream()
                .filter(row -> includes(scope, row))
                .map(row -> withActions(row, actor))
                .toList();
    }

    public Optional<LocationRef> byTag(String tag) {
        UUID actor = actor();
        permission(actor);
        var scope = scope(actor, false);
        return jdbc
                .query(
                        "select * from asset.location where tag_no=? and status='ACTIVE'",
                        this::map,
                        tag)
                .stream()
                .filter(row -> includes(scope, row))
                .findFirst()
                .map(row -> withActions(row, actor));
    }

    public UUID effectiveOwner(UUID id) {
        return get(id).effectiveOwnerOrgId();
    }

    public UUID unitOf(UUID id) {
        return get(id).unitId();
    }

    public boolean isUnder(UUID id, UUID ancestor) {
        return get(id).path().startsWith(get(ancestor).path());
    }

    public PageResult<LocationOwnerHistory> history(UUID id, int page, int size) {
        get(id);
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE)
            throw new BizException(CommonErrors.BAD_REQUEST);
        long total =
                jdbc.queryForObject(
                        "select count(*) from asset.location_owner_hist where location_id=?",
                        Long.class,
                        id);
        var items =
                jdbc.query(
                        "select * from asset.location_owner_hist where location_id=? order by changed_at desc,id desc limit ? offset ?",
                        (rs, index) ->
                                new LocationOwnerHistory(
                                        rs.getObject("id", UUID.class),
                                        rs.getObject("location_id", UUID.class),
                                        rs.getObject("old_owner_org_id", UUID.class),
                                        rs.getObject("new_owner_org_id", UUID.class),
                                        rs.getInt("affected_count"),
                                        rs.getString("reason"),
                                        rs.getObject("changed_by", UUID.class),
                                        rs.getObject("changed_at", OffsetDateTime.class)),
                        id,
                        size,
                        ((long) page - 1) * size);
        return new PageResult<>(items, total, page, size);
    }

    private LocationRef withActions(LocationRef row, UUID actor) {
        List<ActionInfo> actions = new java.util.ArrayList<>();
        if ("ACTIVE".equals(row.status()) && permissions.has(actor, "asset:location:owner")) {
            var write = scope(actor, true);
            var descendants =
                    jdbc.query(
                            "select * from asset.location where path like ?",
                            this::map,
                            row.path() + "%");
            if (!descendants.isEmpty()
                    && descendants.stream()
                            .allMatch(
                                    node -> {
                                        UUID owner = node.effectiveOwnerOrgId();
                                        return write.includesDocument(
                                                node.id(),
                                                new DocumentScope(
                                                        owner == null ? Set.of() : Set.of(owner),
                                                        null,
                                                        null,
                                                        true,
                                                        false,
                                                        false),
                                                true);
                                    }))
                actions.add(new ActionInfo("set-owner", "设置属地", "设置属地", true));
        }
        if (permissions.has(actor, "asset:location:edit")) {
            var write = scope(actor, true);
            if (writeIncludes(write, row)) {
                if ("ACTIVE".equals(row.status())) {
                    actions.add(new ActionInfo("edit", "修改位置", "修改位置", false));
                    var descendants =
                            jdbc.query(
                                    "select * from asset.location where path like ?",
                                    this::map,
                                    row.path() + "%");
                    if (!descendants.isEmpty()
                            && descendants.stream().allMatch(node -> writeIncludes(write, node)))
                        actions.add(new ActionInfo("move", "移动位置", "移动位置", true));
                    boolean hasActiveChild =
                            Boolean.TRUE.equals(
                                    jdbc.queryForObject(
                                            "select exists(select 1 from asset.location where parent_id=? and status='ACTIVE')",
                                            Boolean.class,
                                            row.id()));
                    if (!hasActiveChild
                            && !LocationEquipmentOccupancy.installed(jdbc, row.id())
                            && !usage.isEmpty()
                            && usage.stream().allMatch(provider -> provider.canDisable(row.id()))
                            && !LocationEquipmentOccupancy.installed(jdbc, row.id()))
                        actions.add(new ActionInfo("disable", "停用位置", "停用位置", true));
                } else {
                    boolean parentAllowed =
                            row.parentId() == null
                                    || jdbc.query(SELECT_ONE, this::map, row.parentId()).stream()
                                            .anyMatch(
                                                    parent ->
                                                            "ACTIVE".equals(parent.status())
                                                                    && writeIncludes(
                                                                            write, parent));
                    if (parentAllowed) actions.add(new ActionInfo("enable", "启用位置", "启用位置", true));
                }
            }
        }
        return new LocationRef(
                row.id(),
                row.parentId(),
                row.nodeType(),
                row.code(),
                row.tagNo(),
                row.name(),
                row.path(),
                row.depth(),
                row.ownerOrgId(),
                row.effectiveOwnerOrgId(),
                row.unitId(),
                row.status(),
                row.statusName(),
                row.version(),
                row.mainItemNo(),
                row.relationType(),
                row.positionGroupId(),
                row.inspectionPoint(),
                row.tagSource(),
                row.supplementBasis(),
                row.description(),
                row.sort(),
                actions);
    }

    private LocationRef map(ResultSet rs, int index) throws SQLException {
        String status = rs.getString("status");
        return new LocationRef(
                rs.getObject("id", UUID.class),
                rs.getObject("parent_id", UUID.class),
                rs.getString("node_type"),
                rs.getString("code"),
                rs.getString("tag_no"),
                rs.getString("name"),
                rs.getString("path"),
                rs.getInt("depth"),
                rs.getObject("owner_org_id", UUID.class),
                rs.getObject("effective_owner_org_id", UUID.class),
                rs.getObject("unit_id", UUID.class),
                status,
                "ACTIVE".equals(status) ? "启用" : "停用",
                rs.getInt("version"),
                rs.getString("main_item_no"),
                rs.getString("relation_type"),
                rs.getObject("position_group_id", UUID.class),
                rs.getBoolean("inspection_point"),
                rs.getString("tag_source"),
                rs.getString("supplement_basis"),
                rs.getString("description"),
                rs.getInt("sort"),
                List.of());
    }

    private boolean includes(ScopeFilter filter, LocationRef row) {
        return includes(filter, row.id(), row.effectiveOwnerOrgId());
    }

    static boolean includes(ScopeFilter filter, UUID id, UUID owner) {
        return filter.includesDocument(
                id,
                new DocumentScope(
                        owner == null ? Set.of() : Set.of(owner), null, null, true, false, false),
                false);
    }

    private void require(ScopeFilter filter, LocationRef row) {
        if (!includes(filter, row)) throw notFound();
    }

    private boolean writeIncludes(ScopeFilter filter, LocationRef row) {
        UUID owner = row.effectiveOwnerOrgId();
        return filter.includesDocument(
                row.id(),
                new DocumentScope(
                        owner == null ? Set.of() : Set.of(owner), null, null, true, false, false),
                true);
    }

    private ScopeFilter scope(UUID actor, boolean write) {
        var result = scopes.scopeOf(actor, "ASSET_LOCATION", write);
        if (result == null
                || !actor.equals(result.userId())
                || !"ASSET_LOCATION".equals(result.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return result;
    }

    // Q-668：关联查询不返回位置详情，无查看权时仍可列出不关联位置的资格。
    Optional<ScopeFilter> readableScope() {
        UUID actor = actor();
        return canView(actor) ? Optional.of(scope(actor, false)) : Optional.empty();
    }

    private boolean canView(UUID actor) {
        return permissions.has(actor, "asset:location:view");
    }

    private void permission(UUID actor) {
        if (!canView(actor)) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private BizException notFound() {
        return new BizException(CommonErrors.NOT_FOUND);
    }
}
