package com.plant.eam.asset.app;

import com.plant.eam.asset.domain.AssetErrors;
import com.plant.eam.attr.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;

/** Q-568：仅写入资格前置，无登记保存或动态引用授权。 */
@Service
@NoDataScope(reason = "Q-568：复用真实edit/父WRITE/version锁后，只绑定ID查asset种类；模板元数据经attr API，不保存业务数据")
public class SpecialRegistrationEligibilityGuard {
    private final EquipmentStatusWriteGuard equipment;
    private final AttrTemplateApi templates;
    private final JdbcTemplate jdbc;

    public SpecialRegistrationEligibilityGuard(
            EquipmentStatusWriteGuard equipment, AttrTemplateApi templates, JdbcTemplate jdbc) {
        this.equipment = equipment;
        this.templates = templates;
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<TemplateVersionRef> require(
            UUID id, Integer parentVersion, UUID templateVersion, JsonNode attrs) {
        var identity = SecurityContextHolder.getContext().getAuthentication();
        var locked = equipment.lockForEdit(id, parentVersion);
        if (!locked.equipment().specialEquipment())
            throw new BizException(AssetErrors.SPECIAL_REGISTRATION_FLAG_REQUIRED);
        String kind = kind(id);
        var selected = selection(kind);
        if (selected.isEmpty()) {
            if (templateVersion != null) throw new BizException(CommonErrors.VERSION_CONFLICT);
            if (attrs != null && !attrs.isNull() && (!attrs.isObject() || !attrs.isEmpty()))
                throw new BizException(CommonErrors.VALIDATION_FAILED);
        } else if (!selected.get().versionId().equals(templateVersion))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        var after = equipment.lockForEdit(id, parentVersion);
        if (!locked.equals(after) || !kind.equals(kind(id)) || !selected.equals(selection(kind)))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (identity == null || identity != SecurityContextHolder.getContext().getAuthentication())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return selected.map(this::copy);
    }

    private String kind(UUID id) {
        var result =
                jdbc.queryForList(
                        "select se_kind_code from asset.equipment where id=?", String.class, id);
        if (result.size() != 1) throw new BizException(CommonErrors.NOT_FOUND);
        String kind = result.getFirst();
        if (kind == null || kind.isBlank()) throw new BizException(CommonErrors.VALIDATION_FAILED);
        return kind;
    }

    private Optional<TemplateVersionRef> selection(String kind) {
        boolean configured = templates.hasApplicableBinding("SE_REG", kind);
        var selected = templates.templateFor("SE_REG", kind);
        if (selected == null) throw new BizException(CommonErrors.ACCESS_DENIED);
        if (selected.isEmpty()) {
            if (configured)
                throw new BizException(AssetErrors.SPECIAL_REGISTRATION_TEMPLATE_UNAVAILABLE);
            return Optional.empty();
        }
        var ref = selected.get();
        if (!configured
                || !"SE_REG".equals(ref.targetKind())
                || ref.templateId() == null
                || ref.versionId() == null
                || ref.definition() == null
                || !ref.definition().isObject()
                || (ref.targetRef() != null && !kind.equals(ref.targetRef())))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return Optional.of(copy(ref));
    }

    private TemplateVersionRef copy(TemplateVersionRef ref) {
        return new TemplateVersionRef(
                ref.templateId(),
                ref.versionId(),
                ref.versionNo(),
                ref.targetKind(),
                ref.targetRef(),
                ref.definition().deepCopy());
    }
}
