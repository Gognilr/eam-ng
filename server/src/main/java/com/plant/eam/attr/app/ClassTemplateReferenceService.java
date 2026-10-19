package com.plant.eam.attr.app;

import com.plant.eam.attr.api.*;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.attr.spi.AttrClassReferenceGuard;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-467：模板配置引用由唯一归属SPI锁有效叶分类并复核型号写范围，只查询attr拥有表")
public class ClassTemplateReferenceService implements ClassTemplateReferenceApi {
    private final JdbcTemplate jdbc;
    private final AttrTemplateApi templates;
    private final ObjectMapper mapper;
    private final List<AttrClassReferenceGuard> guards;

    public ClassTemplateReferenceService(
            JdbcTemplate jdbc,
            AttrTemplateApi templates,
            ObjectMapper mapper,
            List<AttrClassReferenceGuard> guards) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.templates = Objects.requireNonNull(templates);
        this.mapper = Objects.requireNonNull(mapper);
        this.guards = List.copyOf(guards);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public TemplateVersionRef requireCurrent(UUID classId, UUID versionId) {
        UUID actor = actor();
        if (!TransactionSynchronizationManager.isActualTransactionActive() || guards.size() != 1)
            throw denied();
        if (classId == null || versionId == null) throw new BizException(CommonErrors.BAD_REQUEST);
        var guard = guards.getFirst();
        guard.lockWritableTarget(classId);
        same(actor);
        var candidate = resolve(actor, classId);
        if (!versionId.equals(candidate.versionId())) throw changed();
        var rows =
                jdbc.query(
                        """
            select t.id as template_id,t.current_version_id,t.target_kind,t.target_ref,t.enabled,
              v.version_no,v.status,v.definition::text as definition
            from sys.attr_template t join sys.attr_template_version v on v.id=t.current_version_id and v.template_id=t.id
            where t.id=? and v.id=? for share of t,v
            """,
                        (rs, n) ->
                                new Locked(
                                        rs.getObject("template_id", UUID.class),
                                        rs.getObject("current_version_id", UUID.class),
                                        rs.getString("target_kind"),
                                        rs.getString("target_ref"),
                                        rs.getBoolean("enabled"),
                                        rs.getInt("version_no"),
                                        rs.getString("status"),
                                        rs.getString("definition")),
                        candidate.templateId(),
                        versionId);
        same(actor);
        if (rows.size() != 1) throw changed();
        var locked = rows.getFirst();
        if (!locked.enabled()
                || !"PUBLISHED".equals(locked.status())
                || !versionId.equals(locked.versionId())
                || !candidate.templateId().equals(locked.templateId())
                || !"EQUIP_CLASS".equals(locked.kind())
                || (locked.ref() != null && !classId.toString().equals(locked.ref()))
                || !Objects.equals(candidate.targetRef(), locked.ref())
                || candidate.versionNo() != locked.versionNo()) throw changed();
        guard.lockWritableTarget(classId);
        same(actor);
        var current = resolve(actor, classId);
        if (!versionId.equals(current.versionId())
                || !locked.templateId().equals(current.templateId())
                || !Objects.equals(locked.ref(), current.targetRef())) throw changed();
        guard.lockWritableTarget(classId);
        same(actor);
        var definition = mapper.readTree(locked.definition());
        if (definition == null || !definition.isObject()) throw changed();
        return new TemplateVersionRef(
                locked.templateId(),
                locked.versionId(),
                locked.versionNo(),
                locked.kind(),
                locked.ref(),
                definition);
    }

    private TemplateVersionRef resolve(UUID actor, UUID classId) {
        var found = templates.templateFor("EQUIP_CLASS", classId.toString());
        same(actor);
        if (found == null) throw denied();
        var result = found.orElseThrow(this::changed);
        if (result.templateId() == null
                || result.versionId() == null
                || !"EQUIP_CLASS".equals(result.targetKind())
                || (result.targetRef() != null && !classId.toString().equals(result.targetRef())))
            throw denied();
        return result;
    }

    private void same(UUID actor) {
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

    private BizException changed() {
        return new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
    }

    record Locked(
            UUID templateId,
            UUID versionId,
            String kind,
            String ref,
            boolean enabled,
            int versionNo,
            String status,
            String definition) {}
}
