package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-471：所属叶分类独立WRITE范围及可信型号权限前后校验，根到叶/制造商锁；只写asset自己的型号并经attr API校验参数")
public class ModelCreationService {
    // hardcode-ok: B01型号数据库字段容量。
    private static final int MODEL_NO_LIMIT = 100, REMARK_LIMIT = 300;
    private final JdbcTemplate jdbc;
    private final ModelTemplateReferenceGuard guard;
    private final ModelTemplateDefaultsApi defaults;
    private final ModelApi models;
    private final AuditApi audit;
    private final Clock clock;
    private final Ids ids;

    public ModelCreationService(
            JdbcTemplate jdbc,
            ModelTemplateReferenceGuard guard,
            ModelTemplateDefaultsApi defaults,
            ModelApi models,
            AuditApi audit,
            Clock clock,
            Ids ids) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.guard = Objects.requireNonNull(guard);
        this.defaults = Objects.requireNonNull(defaults);
        this.models = Objects.requireNonNull(models);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        this.ids = Objects.requireNonNull(ids);
    }

    @Transactional
    public ModelView create(ModelCreateRequest request) {
        var actor = actor();
        if (request == null
                || request.classId() == null
                || request.manufacturerId() == null
                || request.modelNo() == null
                || request.modelNo().isBlank()
                || request.modelNo().length() > MODEL_NO_LIMIT
                || (request.remark() != null && request.remark().length() > REMARK_LIMIT))
            throw new BizException(CommonErrors.BAD_REQUEST);
        references(actor, request);
        UUID id = ids.newId();
        var validated =
                defaults.validateForModel(
                        id,
                        request.classId(),
                        request.attrVersionId(),
                        request.commonAttrs(),
                        true);
        references(actor, request);
        if (validated == null || validated.validation() == null) throw denied();
        if (!validated.validation().valid())
            throw new BizException(AssetErrors.MODEL_PARAMETERS_INVALID);
        if (!validated.validation().errors().isEmpty()
                || validated.values() == null
                || !validated.values().isObject()
                || !Objects.equals(validated.templateVersionId(), request.attrVersionId())
                || (!validated.values().isEmpty() && validated.templateVersionId() == null))
            throw denied();
        var values = validated.values();
        var requested = request.commonAttrs();
        if (requested == null || requested.isNull()) {
            if (!values.isEmpty()) throw denied();
        } else if (!requested.equals(values)) throw denied();
        references(actor, request);
        // Q-488：PG保存到微秒，回读比较同一Instant而不是时区表示。
        var createdAt = OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        try {
            jdbc.update(
                    "insert into asset.model(id,manufacturer_id,model_no,class_id,common_attrs,attr_version_id,remark,created_by,created_at) values(?,?,?,?,cast(? as jsonb),?,?,?,?)",
                    id,
                    request.manufacturerId(),
                    request.modelNo(),
                    request.classId(),
                    values.toString(),
                    validated.templateVersionId(),
                    request.remark(),
                    actor.userId(),
                    createdAt);
        } catch (DataIntegrityViolationException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause())
                if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState()))
                    throw new BizException(AssetErrors.MODEL_DUPLICATE);
            throw failure;
        }
        references(actor, request);
        defaults.bindForModel(id);
        references(actor, request);
        var after = models.get(id);
        references(actor, request);
        createdValues(actor, request, id, values, validated.templateVersionId(), createdAt, after);
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.model.create",
                                "asset",
                                "ASSET_MODEL",
                                id,
                                actor.userId(),
                                actor.getUsername(),
                                "新建范围内型号",
                                Map.of("after", after)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        references(actor, request);
        var result = models.get(id);
        createdValues(actor, request, id, values, validated.templateVersionId(), createdAt, result);
        if (result.enabled() != after.enabled()
                || result.version() != after.version()
                || !Objects.equals(result.updatedAt(), after.updatedAt())
                || !Objects.equals(result.updatedBy(), after.updatedBy())) throw denied();
        references(actor, request);
        var finalValidation =
                defaults.validateForModel(
                        id, request.classId(), request.attrVersionId(), values, true);
        if (finalValidation == null
                || finalValidation.validation() == null
                || !finalValidation.validation().valid()
                || !finalValidation.validation().errors().isEmpty()
                || !values.equals(finalValidation.values())
                || !Objects.equals(
                        validated.templateVersionId(), finalValidation.templateVersionId()))
            throw denied();
        return result;
    }

    private void createdValues(
            UserPrincipal actor,
            ModelCreateRequest request,
            UUID id,
            tools.jackson.databind.JsonNode values,
            UUID templateVersion,
            OffsetDateTime createdAt,
            ModelView row) {
        same(actor);
        if (row == null
                || !id.equals(row.id())
                || !request.manufacturerId().equals(row.manufacturerId())
                || !request.modelNo().equals(row.modelNo())
                || !request.classId().equals(row.classId())
                || !values.equals(row.commonAttrs())
                || !Objects.equals(templateVersion, row.attrVersionId())
                || !Objects.equals(request.remark(), row.remark())
                || !actor.userId().equals(row.createdBy())
                || row.createdAt() == null
                || !createdAt.toInstant().equals(row.createdAt().toInstant())) throw denied();
    }

    private void references(UserPrincipal actor, ModelCreateRequest request) {
        same(actor);
        guard.lockWritableTarget(request.classId());
        same(actor);
        var rows =
                jdbc.query(
                        "select enabled from asset.manufacturer where id=? for update",
                        (rs, n) -> rs.getBoolean("enabled"),
                        request.manufacturerId());
        same(actor);
        if (rows.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        if (!rows.getFirst()) throw new BizException(AssetErrors.MANUFACTURER_ACTION_INVALID);
        guard.lockWritableTarget(request.classId());
        same(actor);
    }

    private UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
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
