package com.plant.eam.asset.app;

import com.plant.eam.asset.api.ClassificationApi;
import com.plant.eam.asset.api.ClassificationTemplateBindingResult;
import com.plant.eam.attr.api.ClassTemplateBindingApi;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@NoDataScope(reason = "Q-451：模板仅经attr拥有API复制，分类锁/版本及实时写范围由asset拥有守卫实施")
public class ClassificationTemplateBindingService {
    // hardcode-ok: Q-451绑定原因字段的接口容量，不是业务时限或策略。
    private static final int MAX_REASON_LENGTH = 300;
    private final JdbcTemplate jdbc;
    private final ClassificationTemplateGuard guard;
    private final ClassTemplateBindingApi bindings;
    private final ClassificationApi classes;
    private final AuditApi audit;
    private final Clock clock;

    public ClassificationTemplateBindingService(
            JdbcTemplate jdbc,
            ClassificationTemplateGuard guard,
            ClassTemplateBindingApi bindings,
            ClassificationApi classes,
            AuditApi audit,
            Clock clock) {
        this.jdbc = jdbc;
        this.guard = guard;
        this.bindings = bindings;
        this.classes = classes;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public ClassificationTemplateBindingResult bind(
            UUID classId, Integer version, UUID sourceId, Long sourceVersion, String reason) {
        UUID actor = guard.actor();
        var row = guard.writable(classId);
        if (version == null
                || version < 0
                || sourceVersion == null
                || sourceVersion < 0
                || sourceId == null
                || reason == null
                || reason.isBlank()
                || reason.length() > MAX_REASON_LENGTH)
            throw new BizException(CommonErrors.BAD_REQUEST);
        if (row.version() != version) throw new BizException(CommonErrors.VERSION_CONFLICT);
        var copied = bindings.copyPublished(sourceId, sourceVersion, classId);
        if (!actor.equals(guard.actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
        guard.writable(classId);
        if (copied == null
                || !"EQUIP_CLASS".equals(copied.targetKind())
                || !classId.toString().equals(copied.targetRef())
                || sourceId.equals(copied.templateId()))
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        int changed =
                jdbc.update(
                        "update asset.equip_class set version=version+1,updated_by=?,updated_at=? where id=? and version=?",
                        actor,
                        OffsetDateTime.now(clock),
                        classId,
                        version);
        if (changed != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        var principal =
                (UserPrincipal)
                        SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "asset.class.bind-template",
                                "asset",
                                "ASSET_CLASS",
                                classId,
                                actor,
                                principal.getUsername(),
                                "复制并绑定子类独立模板",
                                Map.of(
                                        "sourceTemplateId",
                                        sourceId,
                                        "templateId",
                                        copied.templateId(),
                                        "templateVersionId",
                                        copied.versionId(),
                                        "reason",
                                        reason)))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
        if (!actor.equals(guard.actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
        guard.writable(classId);
        var result = classes.get(classId);
        if (!actor.equals(guard.actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
        guard.writable(classId);
        return new ClassificationTemplateBindingResult(result, copied);
    }
}
