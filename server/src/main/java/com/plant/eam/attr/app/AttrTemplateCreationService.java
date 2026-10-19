package com.plant.eam.attr.app;

import com.plant.eam.attr.api.AttrTemplateDetail;
import com.plant.eam.attr.domain.AttrErrors;
import com.plant.eam.attr.spi.AttrClassBindingGuard;
import com.plant.eam.attr.spi.AttrTemplatePermissionGuard;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.List;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/** 规格：Q-476。平台HTTP的新精确子类绑定也须经归属模块守卫。 */
@Service
public class AttrTemplateCreationService {
    private final AttrTemplateService templates;
    private final List<AttrClassBindingGuard> guards;
    private final List<AttrTemplatePermissionGuard> permissionGuards;

    public AttrTemplateCreationService(
            AttrTemplateService templates,
            List<AttrClassBindingGuard> guards,
            List<AttrTemplatePermissionGuard> permissionGuards) {
        this.templates = java.util.Objects.requireNonNull(templates);
        this.guards = List.copyOf(guards);
        this.permissionGuards = List.copyOf(permissionGuards);
    }

    @Transactional
    public AttrTemplateDetail create(
            String code,
            String name,
            String targetKind,
            String targetRef,
            String description,
            JsonNode definition) {
        if (!"EQUIP_CLASS".equals(targetKind) || targetRef == null)
            return templates.createTemplate(
                    code, name, targetKind, targetRef, description, definition);
        UUID classId;
        try {
            classId = UUID.fromString(targetRef);
        } catch (IllegalArgumentException failure) {
            throw new BizException(AttrErrors.DEFINITION_INVALID, "设备子类绑定必须为真实分类UUID");
        }
        UUID actor = actor();
        same(actor);
        if (guards.size() != 1) throw denied();
        var guard = guards.getFirst();
        guard.lockWritableTarget(classId);
        same(actor);
        var result =
                templates.createTemplate(
                        code,
                        name,
                        targetKind,
                        classId.toString(),
                        description,
                        definition == null ? null : definition.deepCopy());
        same(actor);
        guard.lockWritableTarget(classId);
        same(actor);
        if (result == null
                || !"EQUIP_CLASS".equals(result.targetKind())
                || !classId.toString().equals(result.targetRef())) throw denied();
        return result;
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
        if (!actor.equals(actor())) throw denied();
        // 规格：Q-480/Q-483，实时权限通过使用方拥有的唯一SPI复核，不能用入口权限替代。
        if (permissionGuards.size() != 1) throw denied();
        UUID verifiedActor = permissionGuards.getFirst().requireEditor(actor);
        if (!actor.equals(verifiedActor) || !actor.equals(actor())) throw denied();
    }

    private BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }
}
