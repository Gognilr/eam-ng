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
public class EquipmentStatusActions {
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> ownership;

    public EquipmentStatusActions(
            PermissionApi permissions, UserScopeApi scopes, List<DocScopeApi> ownership) {
        this.permissions = permissions;
        this.scopes = scopes;
        this.ownership = List.copyOf(ownership);
    }

    List<ActionInfo> actions(UUID actor, EquipmentRef parent) {
        check(actor);
        boolean allowed = permissions.has(actor, "asset:equipment:status");
        check(actor);
        boolean editable = permissions.has(actor, "asset:equipment:edit");
        check(actor);
        if (!allowed && !editable) return List.of();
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
        allowed = permissions.has(actor, "asset:equipment:status");
        check(actor);
        editable = permissions.has(actor, "asset:equipment:edit");
        check(actor);
        if (!scope.includesDocument(parent.id(), owned, true)) return List.of();
        var result = new ArrayList<ActionInfo>();
        if (editable) result.add(new ActionInfo("edit", "维护设备", "修改通用档案与参数", false));
        if (allowed) {
            if (EquipmentStatusChangeService.MANUAL_USE.contains(parent.useStatus()))
                result.add(new ActionInfo("set-use-status", "调整使用状态", "调整使用状态", true));
            result.add(new ActionInfo("set-tech-status", "评定技术状况", "评定技术状况", true));
        }
        return List.copyOf(result);
    }

    private void check(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !actor.equals(user.userId())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
