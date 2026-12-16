package com.plant.eam.asset.imports;

import static com.plant.eam.asset.imports.LocationImportSheet.*;

import com.plant.eam.asset.api.LocationRef;
import com.plant.eam.asset.app.LocationQueryService;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.security.*;
import com.plant.eam.org.api.OrgUnitNameReferenceApi;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 与位置命令保持锁序一致，确认后的写入仍由正式命令复核。不可见标识不返回候选资料。 */
@Component
class LocationImportAccess {
    private static final String LOCATION = "ASSET_LOCATION";
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final LocationQueryService locations;
    private final OrgUnitNameReferenceApi organizations;

    LocationImportAccess(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            UserScopeApi scopes,
            LocationQueryService locations,
            OrgUnitNameReferenceApi organizations) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.locations = locations;
        this.organizations = organizations;
    }

    void begin(ImportContext context) {
        requireActor(context);
        if (context.confirming()) {
            if (context.jobId() == null
                    || !TransactionSynchronizationManager.isActualTransactionActive()
                    || TransactionSynchronizationManager.isCurrentTransactionReadOnly())
                throw new BizException(CommonErrors.ACCESS_DENIED);
            jdbc.execute("lock table asset.location in share row exclusive mode");
            jdbc.execute("lock table asset.position_group in share row exclusive mode");
            requireActor(context);
        }
    }

    private void requireActor(ImportContext context) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || context.operatorId() == null
                || !context.operatorId().equals(p.userId()))
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        for (String permission : PERMISSIONS) {
            if (!permissions.has(context.operatorId(), permission))
                throw new BizException(CommonErrors.ACCESS_DENIED);
        }
    }

    OrgUnitNameReferenceApi.Match owner(String name, ImportContext context) {
        var actor = context.operatorId();
        if (!permissions.has(actor, "asset:location:owner")
                || !permissions.has(actor, "sys:org:view"))
            throw invalid("ownerName", "指定属地需要维护属地与查看组织权限");
        return organizations
                .uniqueActive(name, scopes.scopeOf(actor, "ORG_UNIT", false), context.confirming())
                .orElseThrow(() -> invalid("ownerName", "无法唯一匹配可用属地，请核对组织名称和权限"));
    }

    private record Identity(UUID id, UUID owner, String status) {}

    private static Identity identity(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Identity(
                rs.getObject("id", UUID.class),
                rs.getObject("effective_owner_org_id", UUID.class),
                rs.getString("status"));
    }

    LocationRef byCode(String code, String field, ImportContext context) {
        var matches =
                jdbc.query(
                        "select id,effective_owner_org_id,status from asset.location where code=?",
                        LocationImportAccess::identity,
                        code);
        return matches.isEmpty() ? null : read(matches, field, context);
    }

    LocationRef byTag(String tag, String field, ImportContext context) {
        // T08 没有内码：曾被其他位置使用的位号不能唯一识别旧文件中的对象。
        return read(
                jdbc.query(
                        "select id,effective_owner_org_id,status from asset.location where tag_no=? order by id limit 2",
                        LocationImportAccess::identity,
                        tag),
                field,
                context);
    }

    private LocationRef read(List<Identity> found, String field, ImportContext context) {
        if (found.size() != 1 || !"ACTIVE".equals(found.getFirst().status()))
            throw unavailable(field);
        var target = found.getFirst();
        requireScope(target.id(), target.owner(), field, context);
        return locations.get(target.id());
    }

    void requireScope(UUID id, UUID owner, String field, ImportContext context) {
        var document =
                new DocumentScope(
                        owner == null ? Set.of() : Set.of(owner), null, null, true, false, false);
        for (boolean write : List.of(false, true)) {
            var scope = scopes.scopeOf(context.operatorId(), LOCATION, write);
            if (scope == null
                    || !context.operatorId().equals(scope.userId())
                    || !LOCATION.equals(scope.docType())
                    || !scope.includesDocument(id, document, write)) throw unavailable(field);
        }
    }

    void requireIdentity(UUID target, UUID parent, boolean plannedParent, String tag, String name) {
        boolean conflict;
        if (tag != null) {
            conflict =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "select exists(select 1 from asset.location where tag_no=? and id is distinct from ?::uuid)",
                                    Boolean.class,
                                    tag,
                                    target));
        } else if (!plannedParent) {
            conflict =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "select exists(select 1 from asset.location where parent_id is not distinct from ?::uuid and tag_no is null and name=? and id is distinct from ?::uuid)",
                                    Boolean.class,
                                    parent,
                                    name,
                                    target));
        } else {
            return;
        }
        if (conflict) throw unavailable(tag != null ? "tagNo" : "name");
    }
}
