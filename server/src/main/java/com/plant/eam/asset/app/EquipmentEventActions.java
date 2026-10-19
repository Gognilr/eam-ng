package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class EquipmentEventActions {
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> ownership;

    public EquipmentEventActions(
            PermissionApi permissions, UserScopeApi scopes, List<DocScopeApi> ownership) {
        this.permissions = permissions;
        this.scopes = scopes;
        this.ownership = List.copyOf(ownership);
    }

    List<ActionInfo> actions(UUID actor, EquipmentRef parent, EquipmentEventRef row) {
        check(actor);
        if (row.voided()) return List.of();
        boolean allowed = permissions.has(actor, "asset:equipment:record");
        check(actor);
        if (!allowed) return List.of();
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            check(actor);
        }
        if (matches != 1) return List.of();
        var scope = scopes.scopeOf(actor, "EQUIPMENT", true);
        check(actor);
        if (scope == null || !actor.equals(scope.userId()) || !"EQUIPMENT".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var owned =
                new DocumentScope(
                        parent.ownerOrgId() == null ? Set.of() : Set.of(parent.ownerOrgId()),
                        parent.specialtyCode(),
                        parent.domainCode(),
                        true,
                        true,
                        true);
        allowed =
                permissions.has(actor, "asset:equipment:record")
                        && scope.includesDocument(parent.id(), owned, true);
        check(actor);
        return allowed ? List.of(new ActionInfo("void", "作废履历", "作废履历", true)) : List.of();
    }

    private void check(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !actor.equals(user.userId())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
