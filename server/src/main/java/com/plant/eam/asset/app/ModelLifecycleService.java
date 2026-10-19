package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-481：所属分类独立WRITE范围及可信权限锁前后/审计后复核，根到叶→制造商→型号锁；只更新asset型号状态")
public class ModelLifecycleService {
    // hardcode-ok: 已实现主数据启停输入容量，Q-481。
    private static final int REASON_LIMIT = 300;
    private final JdbcTemplate jdbc;
    private final ModelApi models;
    private final ModelTemplateReferenceGuard guard;
    private final AuditApi audit;
    private final Clock clock;

    public ModelLifecycleService(
            JdbcTemplate jdbc,
            ModelApi models,
            ModelTemplateReferenceGuard guard,
            AuditApi audit,
            Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.models = Objects.requireNonNull(models);
        this.guard = Objects.requireNonNull(guard);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
    }

    @Transactional
    public ModelView status(UUID id, Integer version, boolean enabled, String reason) {
        var actor = actor();
        var initial = models.get(id);
        if (initial == null || !id.equals(initial.id())) throw denied();
        references(actor, initial, enabled);
        var locked =
                jdbc.query(
                        "select class_id,manufacturer_id from asset.model where id=? for update",
                        (rs, n) ->
                                Map.of(
                                        "class",
                                        rs.getObject("class_id", UUID.class),
                                        "manufacturer",
                                        rs.getObject("manufacturer_id", UUID.class)),
                        id);
        same(actor);
        if (locked.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        if (!initial.classId().equals(locked.getFirst().get("class"))
                || !initial.manufacturerId().equals(locked.getFirst().get("manufacturer")))
            throw denied();
        var before = models.get(id);
        fixedIdentity(initial, before);
        references(actor, before, enabled);
        if (version == null
                || version < 0
                || reason == null
                || reason.isBlank()
                || reason.length() > REASON_LIMIT) throw new BizException(CommonErrors.BAD_REQUEST);
        if (before.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (before.enabled() == enabled) throw new BizException(AssetErrors.MODEL_ACTION_INVALID);
        // Q-489：PG保存到微秒；末次回读核实际写入时刻和可信操作者。
        var updatedAt = OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        int changed =
                jdbc.update(
                        "update asset.model set enabled=?,version=version+1,updated_at=?,updated_by=? where id=? and version=?",
                        enabled,
                        updatedAt,
                        actor.userId(),
                        id,
                        version);
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        references(actor, before, enabled);
        var after = models.get(id);
        retainedValues(actor, before, after, enabled, updatedAt);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                enabled ? "asset.model.enable" : "asset.model.disable",
                                "asset",
                                "ASSET_MODEL",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "维护型号启停",
                                Map.of(
                                        "before",
                                        before.enabled(),
                                        "after",
                                        enabled,
                                        "beforeVersion",
                                        before.version(),
                                        "afterVersion",
                                        after.version(),
                                        "reason",
                                        reason)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        references(actor, before, enabled);
        // 规格：Q-478，不调用当前模板参数校验，也不改变存量参数或版本。
        var result = models.get(id);
        retainedValues(actor, before, result, enabled, updatedAt);
        references(actor, result, enabled);
        return result;
    }

    private void fixedIdentity(ModelView before, ModelView after) {
        if (after == null
                || !before.id().equals(after.id())
                || !before.classId().equals(after.classId())
                || !before.manufacturerId().equals(after.manufacturerId())
                || !before.modelNo().equals(after.modelNo())) throw denied();
    }

    private void retainedValues(
            UserPrincipal actor,
            ModelView before,
            ModelView result,
            boolean enabled,
            OffsetDateTime updatedAt) {
        same(actor);
        fixedIdentity(before, result);
        if (!Objects.equals(before.commonAttrs(), result.commonAttrs())
                || !Objects.equals(before.attrVersionId(), result.attrVersionId())
                || !Objects.equals(before.remark(), result.remark())
                || !sameInstant(before.createdAt(), result.createdAt())
                || !Objects.equals(before.createdBy(), result.createdBy())
                || result.enabled() != enabled
                || result.version() != before.version() + 1
                || !actor.userId().equals(result.updatedBy())
                || !sameInstant(updatedAt, result.updatedAt())) throw denied();
    }

    private boolean sameInstant(OffsetDateTime left, OffsetDateTime right) {
        return left == null
                ? right == null
                : right != null && left.toInstant().equals(right.toInstant());
    }

    private void references(UserPrincipal actor, ModelView row, boolean enabled) {
        same(actor);
        if (row == null) throw denied();
        if (enabled) {
            guard.lockWritableTarget(row.classId());
            same(actor);
            var found =
                    jdbc.query(
                            "select enabled from asset.manufacturer where id=? for update",
                            (rs, n) -> rs.getBoolean("enabled"),
                            row.manufacturerId());
            if (found.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
            if (!found.getFirst()) throw new BizException(AssetErrors.MANUFACTURER_ACTION_INVALID);
            guard.lockWritableTarget(row.classId());
        } else guard.lockWritableHistorical(row.classId());
        same(actor);
    }

    private UserPrincipal actor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p;
    }

    private void same(UserPrincipal expected) {
        if (!expected.userId().equals(actor().userId())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
