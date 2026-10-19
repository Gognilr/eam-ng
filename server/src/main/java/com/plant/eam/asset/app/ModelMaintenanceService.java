package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.ModelTemplateDefaultsApi;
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
import tools.jackson.databind.JsonNode;

@Service
@NoDataScope(reason = "Q-486：固定所属分类的独立WRITE及可信身份权限锁前后/审计后复核；仅写asset型号参数备注，经attr公开API校验")
public class ModelMaintenanceService {
    // hardcode-ok: B01型号备注数据库容量。
    private static final int REMARK_LIMIT = 300;
    private final JdbcTemplate jdbc;
    private final ModelApi models;
    private final ModelTemplateReferenceGuard guard;
    private final ModelTemplateDefaultsApi defaults;
    private final AuditApi audit;
    private final Clock clock;

    public ModelMaintenanceService(
            JdbcTemplate jdbc,
            ModelApi models,
            ModelTemplateReferenceGuard guard,
            ModelTemplateDefaultsApi defaults,
            AuditApi audit,
            Clock clock) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.models = Objects.requireNonNull(models);
        this.guard = Objects.requireNonNull(guard);
        this.defaults = Objects.requireNonNull(defaults);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
    }

    @Transactional
    public ModelView update(UUID id, ModelUpdateRequest request) {
        var actor = actor();
        var initial = models.get(id);
        if (initial == null || !id.equals(initial.id())) throw denied();
        if (request == null
                || request.getVersion() == null
                || request.getVersion() < 0
                || (!request.parametersProvided() && !request.remarkProvided())
                || (request.templateVersionProvided() && !request.parametersProvided())
                || (request.getRemark() != null && request.getRemark().length() > REMARK_LIMIT))
            throw new BizException(CommonErrors.BAD_REQUEST);
        references(actor, initial, request.parametersProvided());
        var locked =
                jdbc.query(
                        "select class_id,manufacturer_id,model_no from asset.model where id=? for update",
                        (rs, n) ->
                                Map.of(
                                        "class",
                                        rs.getObject("class_id", UUID.class),
                                        "manufacturer",
                                        rs.getObject("manufacturer_id", UUID.class),
                                        "modelNo",
                                        rs.getString("model_no")),
                        id);
        same(actor);
        if (locked.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        var ownership = locked.getFirst();
        if (!initial.classId().equals(ownership.get("class"))
                || !initial.manufacturerId().equals(ownership.get("manufacturer"))
                || !initial.modelNo().equals(ownership.get("modelNo"))) throw denied();
        var before = models.get(id);
        fixedIdentity(initial, before);
        references(actor, before, request.parametersProvided());
        if (before.version() != request.getVersion())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        JsonNode values = before.commonAttrs();
        UUID templateVersion = before.attrVersionId();
        if (request.parametersProvided()) {
            var input = request.getCommonAttrs();
            var receipt =
                    defaults.validateForModel(
                            id, before.classId(), request.getAttrVersionId(), input, false);
            references(actor, before, true);
            if (receipt == null || receipt.validation() == null) throw denied();
            if (!receipt.validation().valid())
                throw new BizException(AssetErrors.MODEL_PARAMETERS_INVALID);
            values = receipt.values();
            templateVersion = receipt.templateVersionId();
            if (!receipt.validation().errors().isEmpty()
                    || values == null
                    || !values.isObject()
                    || !Objects.equals(templateVersion, request.getAttrVersionId())
                    || (!values.isEmpty() && templateVersion == null)) throw denied();
            if (input == null || input.isNull()) {
                if (!values.isEmpty()) throw denied();
            } else if (!input.equals(values)) throw denied();
        }
        String remark = request.remarkProvided() ? request.getRemark() : before.remark();
        // timestamptz保存到微秒，回读的时区表示不必与Clock相同，比较同一时刻。
        var time = OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        int changed =
                jdbc.update(
                        "update asset.model set common_attrs=cast(? as jsonb),attr_version_id=?,remark=?,version=version+1,updated_at=?,updated_by=? where id=? and version=?",
                        values == null ? null : values.toString(),
                        templateVersion,
                        remark,
                        time,
                        actor.userId(),
                        id,
                        request.getVersion());
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (request.parametersProvided()) defaults.bindForModel(id);
        references(actor, before, request.parametersProvided());
        var after = models.get(id);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.model.update",
                                "asset",
                                "ASSET_MODEL",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "维护型号参数与备注",
                                Map.of("before", before, "after", after)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        references(actor, before, request.parametersProvided());
        var result = models.get(id);
        fixedIdentity(before, result);
        if (result.enabled() != before.enabled()
                || result.version() != before.version() + 1
                || !Objects.equals(values, result.commonAttrs())
                || !Objects.equals(templateVersion, result.attrVersionId())
                || !Objects.equals(remark, result.remark())
                || !Objects.equals(before.createdBy(), result.createdBy())
                || !Objects.equals(
                        before.createdAt() == null ? null : before.createdAt().toInstant(),
                        result.createdAt() == null ? null : result.createdAt().toInstant())
                || !actor.userId().equals(result.updatedBy())
                || result.updatedAt() == null
                || !time.toInstant().equals(result.updatedAt().toInstant())) throw denied();
        references(actor, result, request.parametersProvided());
        if (request.parametersProvided()) {
            var finalValidation =
                    defaults.validateForModel(id, before.classId(), templateVersion, values, false);
            if (finalValidation == null
                    || finalValidation.validation() == null
                    || !finalValidation.validation().valid()
                    || !finalValidation.validation().errors().isEmpty()
                    || !Objects.equals(values, finalValidation.values())
                    || !Objects.equals(templateVersion, finalValidation.templateVersionId()))
                throw denied();
        }
        return result;
    }

    private void fixedIdentity(ModelView before, ModelView after) {
        if (after == null
                || !before.id().equals(after.id())
                || !before.classId().equals(after.classId())
                || !before.manufacturerId().equals(after.manufacturerId())
                || !before.modelNo().equals(after.modelNo())) throw denied();
    }

    private void references(UserPrincipal actor, ModelView row, boolean parameters) {
        same(actor);
        if (parameters) guard.lockWritableTarget(row.classId());
        else guard.lockWritableHistorical(row.classId());
        same(actor);
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal principal)
                || principal.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return principal;
    }

    private void same(UserPrincipal expected) {
        if (!expected.userId().equals(actor().userId())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
