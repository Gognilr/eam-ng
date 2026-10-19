package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ModelApi;
import com.plant.eam.attr.spi.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@NoDataScope(reason = "Q-493：仅拥有方锁自有型号；ModelApi当前读取及分类独立WRITE范围前后复核，旧值非客户端提供")
public class ModelDefaultsSourceProvider implements AttrModelDefaultsSourceProvider {
    private final JdbcTemplate jdbc;
    private final ModelTemplateReferenceGuard guard;
    private final ObjectProvider<ModelApi> models;

    public ModelDefaultsSourceProvider(
            JdbcTemplate jdbc, ModelTemplateReferenceGuard guard, ObjectProvider<ModelApi> models) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.models = models;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public AttrModelDefaultsSource capture(UUID modelId, UUID classId, boolean creation) {
        UUID actor = actor();
        writable(actor, classId);
        if (creation) {
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "select exists(select 1 from asset.model where id=?)",
                            Boolean.class,
                            modelId))) throw denied();
            writable(actor, classId);
            return new AttrModelDefaultsSource(actor, modelId, classId, true, null, null);
        }
        var initial = models.getObject().get(modelId);
        writable(actor, classId);
        if (initial == null || !modelId.equals(initial.id()) || !classId.equals(initial.classId()))
            throw denied();
        var rows =
                jdbc.query(
                        "select class_id from asset.model where id=? for update",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        modelId);
        writable(actor, classId);
        var locked = models.getObject().get(modelId);
        if (rows.size() != 1
                || !classId.equals(rows.getFirst())
                || locked == null
                || !modelId.equals(locked.id())
                || !classId.equals(locked.classId())) throw denied();
        writable(actor, classId);
        return new AttrModelDefaultsSource(
                actor, modelId, classId, false, locked.attrVersionId(), locked.commonAttrs());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireCurrent(AttrModelDefaultsSource source) {
        if (source == null || !actor().equals(source.actorId())) throw denied();
        writable(source.actorId(), source.classId());
        var rows =
                jdbc.query(
                        "select class_id from asset.model where id=? for update",
                        (rs, n) -> rs.getObject(1, UUID.class),
                        source.modelId());
        if (rows.isEmpty()) {
            if (!source.creation()) throw new BizException(CommonErrors.NOT_FOUND);
        } else {
            var row = models.getObject().get(source.modelId());
            if (row == null
                    || !source.modelId().equals(row.id())
                    || !source.classId().equals(row.classId())
                    || !source.classId().equals(rows.getFirst())) throw denied();
        }
        writable(source.actorId(), source.classId());
    }

    private void writable(UUID actor, UUID classId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !actor.equals(actor())) throw denied();
        guard.lockWritableTarget(classId);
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
