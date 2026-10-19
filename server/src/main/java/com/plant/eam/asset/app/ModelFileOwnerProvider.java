package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ModelApi;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-496：型号文件继承已有型号权限和ASSET_CLASS范围；只查asset自有型号，纯读探测不捕获代理事务异常")
public class ModelFileOwnerProvider implements BusinessFileOwnerProvider {
    private final JdbcTemplate jdbc;
    private final PermissionApi permissions;
    private final DataScopeChecker scopes;
    private final ModelTemplateReferenceGuard guard;
    private final ObjectProvider<ModelApi> models;

    public ModelFileOwnerProvider(
            JdbcTemplate jdbc,
            PermissionApi permissions,
            DataScopeChecker scopes,
            ModelTemplateReferenceGuard guard,
            ObjectProvider<ModelApi> models) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.scopes = scopes;
        this.guard = guard;
        this.models = models;
    }

    @Override
    public String docType() {
        return "ASSET_MODEL";
    }

    @Override
    public boolean canRead(UUID actor, UUID id) {
        if (!actor.equals(actor())
                || !permissions.has(actor, "asset:model:edit")
                || !permissions.has(actor, "asset:class:view")
                || !actor.equals(actor())) return false;
        var rows =
                jdbc.query(
                        "select class_id from asset.model where id=?",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        id);
        boolean allowed = rows.size() == 1 && scopes.canRead("ASSET_CLASS", rows.getFirst());
        return actor.equals(actor()) && allowed;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requireWrite(UUID actor, UUID id) {
        if (!actor.equals(actor())
                || !TransactionSynchronizationManager.isActualTransactionActive()) throw denied();
        var before = models.getObject().get(id);
        if (before == null || !id.equals(before.id())) throw denied();
        guard.lockWritableTarget(before.classId());
        if (!actor.equals(actor())) throw denied();
        var rows =
                jdbc.query(
                        "select class_id from asset.model where id=? for share",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        id);
        var after = models.getObject().get(id);
        if (rows.size() != 1
                || !before.classId().equals(rows.getFirst())
                || after == null
                || !id.equals(after.id())
                || !before.classId().equals(after.classId())) throw denied();
        guard.lockWritableTarget(before.classId());
        if (!actor.equals(actor())) throw denied();
        return actor;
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
