package com.plant.eam.authz.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.spi.OrgUnitReferenceAccessGuard;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "Q-495：授权模块实施现有ORG_UNIT对象READ和sys:org:view，不查询组织业务表")
public class OrgUnitReferenceAccess implements OrgUnitReferenceAccessGuard {
    private final PermissionApi permissions;
    private final DataScopeChecker scopes;

    public OrgUnitReferenceAccess(PermissionApi permissions, DataScopeChecker scopes) {
        this.permissions = permissions;
        this.scopes = scopes;
    }

    @Override
    public UUID requireReadable(UUID organizationId) {
        UUID actor = actor();
        if (!permissions.has(actor, "sys:org:view") || !actor.equals(actor())) throw denied();
        scopes.requireRead("ORG_UNIT", organizationId);
        if (!actor.equals(actor())
                || !permissions.has(actor, "sys:org:view")
                || !actor.equals(actor())) throw denied();
        return actor;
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
