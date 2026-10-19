package com.plant.eam.attr.app;

import com.plant.eam.attr.api.ClassTemplateBindingApi;
import com.plant.eam.attr.api.TemplateVersionRef;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.attr.spi.AttrClassBindingGuard;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@NoDataScope(reason = "Q-451：模板配置复制经归属SPI核源权限和目标分类锁/实时范围，只访问attr拥有表")
public class ClassTemplateBindingService implements ClassTemplateBindingApi {
    private final JdbcTemplate jdbc;
    private final AttrTemplateService templates;
    private final ObjectMapper mapper;
    private final Ids ids;
    private final List<AttrClassBindingGuard> guards;

    public ClassTemplateBindingService(
            JdbcTemplate jdbc,
            AttrTemplateService templates,
            ObjectMapper mapper,
            Ids ids,
            List<AttrClassBindingGuard> guards) {
        this.jdbc = jdbc;
        this.templates = templates;
        this.mapper = mapper;
        this.ids = ids;
        this.guards = List.copyOf(guards);
    }

    @Override
    @Transactional
    public TemplateVersionRef copyPublished(
            UUID sourceTemplateId, long sourceVersion, UUID classId) {
        UUID actor = actor();
        if (sourceTemplateId == null || classId == null || sourceVersion < 0)
            throw new BizException(CommonErrors.BAD_REQUEST);
        if (guards.size() != 1) throw new BizException(CommonErrors.ACCESS_DENIED);
        var guard = guards.getFirst();
        guard.requireReadableSource(null);
        same(actor);
        guard.lockWritableTarget(classId);
        same(actor);
        // Q-451：源模板保持共享锁到提交，目标先由归属模块取得分类行锁。
        var rows =
                jdbc.query(
                        "select t.name,t.description,t.target_kind,t.target_ref,t.enabled,t.version,v.status,v.definition::text from sys.attr_template t left join sys.attr_template_version v on v.id=t.current_version_id where t.id=? for share of t",
                        (rs, n) ->
                                new Source(
                                        rs.getString("name"),
                                        rs.getString("description"),
                                        rs.getString("target_kind"),
                                        rs.getString("target_ref"),
                                        rs.getBoolean("enabled"),
                                        rs.getLong("version"),
                                        rs.getString("status"),
                                        rs.getString("definition")),
                        sourceTemplateId);
        if (rows.isEmpty()) throw new BizException(AttrErrors.TEMPLATE_NOT_FOUND);
        var source = rows.getFirst();
        if (!source.enabled()
                || !"EQUIP_CLASS".equals(source.kind())
                || !"PUBLISHED".equals(source.status())
                || source.version() != sourceVersion)
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        UUID sourceClass = source.ref() == null ? null : sourceClass(source.ref());
        guard.requireReadableSource(sourceClass);
        guard.lockWritableTarget(classId);
        same(actor);
        if (templates.hasExactBinding("EQUIP_CLASS", classId.toString()))
            throw new BizException(AttrErrors.TEMPLATE_CONFLICT);
        JsonNode definition = mapper.readTree(source.definition());
        var copied =
                templates.createTemplate(
                        "EQUIP_CLASS_" + ids.newId().toString().replace("-", ""),
                        source.name(),
                        "EQUIP_CLASS",
                        classId.toString(),
                        source.description(),
                        definition.deepCopy());
        var draft = copied.versions().getFirst();
        templates.publish(draft.id(), draft.version());
        same(actor);
        guard.requireReadableSource(sourceClass);
        guard.lockWritableTarget(classId);
        same(actor);
        var published =
                templates
                        .templateFor("EQUIP_CLASS", classId.toString())
                        .orElseThrow(() -> new BizException(CommonErrors.INTERNAL_ERROR));
        if (!copied.id().equals(published.templateId()))
            throw new BizException(CommonErrors.INTERNAL_ERROR);
        return published;
    }

    private UUID sourceClass(String ref) {
        try {
            return UUID.fromString(ref);
        } catch (IllegalArgumentException e) {
            throw new BizException(AttrErrors.TEMPLATE_STATE_CONFLICT);
        }
    }

    private UUID actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return p.userId();
    }

    private void same(UUID actor) {
        if (!actor.equals(actor())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    private record Source(
            String name,
            String description,
            String kind,
            String ref,
            boolean enabled,
            long version,
            String status,
            String definition) {}
}
