package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationRef;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.spi.AttrClassBindingGuard;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-451：分类目标行锁前后复核可信身份、权限及ASSET_CLASS写范围，不访问attr表")
public class ClassificationTemplateGuard implements AttrClassBindingGuard {
    // hardcode-ok: 主数据标准第5节固定三层分类，模板只能绑定子类。
    private static final int LEAF_CLASS_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final ClassificationApi classes;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final ClassificationCatalogAvailability catalogs;

    public ClassificationTemplateGuard(
            JdbcTemplate jdbc,
            ClassificationApi classes,
            PermissionApi permissions,
            UserScopeApi scopes,
            ClassificationCatalogAvailability catalogs) {
        this.jdbc = jdbc;
        this.classes = classes;
        this.permissions = permissions;
        this.scopes = scopes;
        this.catalogs = java.util.Objects.requireNonNull(catalogs);
    }

    @Override
    public void lockWritableTarget(UUID id) {
        writable(id);
    }

    public ClassificationRef writable(UUID id) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        UUID actor = actor();
        var row = check(actor, id);
        ClassificationAvailability.lock(jdbc, classes, id);
        row = check(actor, id);
        if (row.level() != LEAF_CLASS_LEVEL)
            throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
        if (!row.enabled()) throw new BizException(AssetErrors.CLASS_PART_ACTION_INVALID);
        ClassificationAvailability.requireEnabled(jdbc, id, true);
        catalogs.requireEnabled(row);
        return check(actor, id);
    }

    @Override
    public void requireReadableSource(UUID sourceClassId) {
        UUID actor = actor();
        reader(actor);
        if (sourceClassId != null) {
            var row = classes.get(sourceClassId);
            if (row == null || !sourceClassId.equals(row.id()))
                throw new BizException(CommonErrors.ACCESS_DENIED);
        }
        reader(actor);
    }

    private ClassificationRef check(UUID actor, UUID id) {
        editor(actor);
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        var row = classes.get(id);
        if (row == null || !id.equals(row.id())) throw new BizException(CommonErrors.ACCESS_DENIED);
        var scope = scopes.scopeOf(actor, "ASSET_CLASS", true);
        if (scope == null
                || !actor.equals(scope.userId())
                || !"ASSET_CLASS".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var owned =
                new DocumentScope(
                        Set.of(), row.specialtyCode(), row.domainCode(), false, true, true);
        if (!scope.grants().stream().anyMatch(g -> g.includesDocument(owned)))
            throw new BizException(CommonErrors.NOT_FOUND);
        editor(actor);
        return row;
    }

    private void editor(UUID actor) {
        if (!actor.equals(actor())
                || !permissions.has(actor, "asset:class:view")
                || !permissions.has(actor, "asset:class:edit"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!actor.equals(actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private void reader(UUID actor) {
        if (!actor.equals(actor()) || !permissions.has(actor, "sys:attr:view"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (!actor.equals(actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    public UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }
}
