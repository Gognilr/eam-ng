package com.plant.eam.authz.app;

import com.plant.eam.attr.spi.AttrTemplatePermissionGuard;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 由权限模块真实实现attr拥有的端口，避免反向模块依赖。 */
@Component
class AttrTemplatePermissionProvider implements AttrTemplatePermissionGuard {
    private final PermissionApi permissions;

    AttrTemplatePermissionProvider(PermissionApi permissions) {
        this.permissions = java.util.Objects.requireNonNull(permissions);
    }

    @Override
    public UUID requireEditor(UUID actor) {
        requireSameActor(actor);
        if (!permissions.has(actor, "sys:attr:edit"))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        requireSameActor(actor);
        return actor;
    }

    private void requireSameActor(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal principal)
                || principal.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (actor == null || !actor.equals(principal.userId()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
