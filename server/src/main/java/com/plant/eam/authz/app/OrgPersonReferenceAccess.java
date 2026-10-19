package com.plant.eam.authz.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.org.spi.OrgPersonReferenceAccessGuard;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "Q-494：授权模块实施现有ORG_PERSON对象READ和sys:person:view，不查询人员业务表")
public class OrgPersonReferenceAccess implements OrgPersonReferenceAccessGuard {
    private final PermissionApi permissions;
    private final DataScopeChecker scopes;

    public OrgPersonReferenceAccess(PermissionApi permissions, DataScopeChecker scopes) {
        this.permissions = permissions;
        this.scopes = scopes;
    }

    @Override
    public UUID requireReadable(UUID personId) {
        UUID actor = actor();
        if (!permissions.has(actor, "sys:person:view") || !actor.equals(actor())) throw denied();
        scopes.requireRead("ORG_PERSON", personId);
        if (!actor.equals(actor())
                || !permissions.has(actor, "sys:person:view")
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
