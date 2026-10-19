package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.spi.AttrClassReferenceGuard;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-467：型号引用守卫经ClassificationApi及独立ASSET_CLASS写grant，锁后和末次返回复核可信身份与权限，不读attr表")
public class ModelTemplateReferenceGuard implements AttrClassReferenceGuard {
    // hardcode-ok: 主数据标准第5节固定三层分类，型号必须引用第三级子类。
    private static final int LEAF_LEVEL = 3;
    private final JdbcTemplate jdbc;
    private final ClassificationApi classes;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final ClassificationCatalogAvailability catalogs;

    public ModelTemplateReferenceGuard(
            JdbcTemplate jdbc,
            ClassificationApi classes,
            PermissionApi permissions,
            UserScopeApi scopes,
            ClassificationCatalogAvailability catalogs) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.classes = Objects.requireNonNull(classes);
        this.permissions = Objects.requireNonNull(permissions);
        this.scopes = Objects.requireNonNull(scopes);
        this.catalogs = Objects.requireNonNull(catalogs);
    }

    @Override
    public void lockWritableTarget(UUID id) {
        UUID actor = actor();
        var parent = lockWritableHistorical(id);
        ClassificationAvailability.requireEnabled(jdbc, id, true);
        catalogs.requireEnabled(parent);
        check(actor, id);
    }

    /** 规格：Q-481，停用历史型号须有写范围，但不以引用启用状态阻止维护。 */
    public ClassificationRef lockWritableHistorical(UUID id) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw denied();
        UUID actor = actor();
        check(actor, id);
        ClassificationAvailability.lock(jdbc, classes, id);
        var parent = check(actor, id);
        if (parent.level() != LEAF_LEVEL)
            throw new BizException(AssetErrors.CLASSIFICATION_INPUT_INVALID);
        return check(actor, id);
    }

    private ClassificationRef check(UUID actor, UUID id) {
        editor(actor);
        if (id == null) throw new BizException(CommonErrors.NOT_FOUND);
        var row = classes.get(id);
        editor(actor);
        if (row == null || !id.equals(row.id())) throw denied();
        var scope = scopes.scopeOf(actor, "ASSET_CLASS", true);
        editor(actor);
        if (scope == null
                || !actor.equals(scope.userId())
                || !"ASSET_CLASS".equals(scope.docType())) throw denied();
        var owned =
                new DocumentScope(
                        Set.of(), row.specialtyCode(), row.domainCode(), false, true, true);
        if (!scope.grants().stream().anyMatch(grant -> grant.includesDocument(owned)))
            throw new BizException(CommonErrors.NOT_FOUND);
        editor(actor);
        return row;
    }

    private void editor(UUID actor) {
        if (!actor.equals(actor())
                || !permissions.has(actor, "asset:class:view")
                || !permissions.has(actor, "asset:model:edit")) throw denied();
        if (!actor.equals(actor())) throw denied();
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
