package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentChangeRef;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.lifecycle.api.ActionInfo;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** B01第4节：设备变动申请可用动作；按状态与已接入的提交、撤销、执行权限计算。 */
@Component
class EquipmentChangeActions {
    // hardcode-ok: B01第4节设备变动状态骨架；Q-584报废提交/执行及批准撤销同时核设备WRITE。
    private static final Set<String> CANCELLABLE = Set.of("DRAFT", "APPROVED");
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> ownership;

    EquipmentChangeActions(
            PermissionApi permissions, UserScopeApi scopes, List<DocScopeApi> ownership) {
        this.permissions = permissions;
        this.scopes = scopes;
        this.ownership = List.copyOf(ownership);
    }

    List<ActionInfo> actions(UUID actor, EquipmentChangeRef change) {
        check(actor);
        boolean canApply = permissions.has(actor, "asset:change:apply");
        check(actor);
        boolean canExecute = permissions.has(actor, "asset:change:execute");
        check(actor);
        if (!canApply && !canExecute) return List.of();
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIP_CHANGE".equals(provider.docType())) matches++;
            check(actor);
        }
        if (matches != 1) return List.of();
        var scope = scopes.scopeOf(actor, "EQUIP_CHANGE", true);
        check(actor);
        if (scope == null
                || !actor.equals(scope.userId())
                || !"EQUIP_CHANGE".equals(scope.docType()))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        var owned =
                new DocumentScope(
                        change.ownerOrgId() == null ? Set.of() : Set.of(change.ownerOrgId()),
                        change.specialtyCode(),
                        change.domainCode(),
                        true,
                        true,
                        true);
        if (!scope.includesDocument(change.id(), owned, true)) return List.of();
        var result = new ArrayList<ActionInfo>();
        if (canApply
                && "DRAFT".equals(change.status())
                && (!"SCRAP".equals(change.changeType())
                        || canWriteEquipment(actor, change.equipmentId())))
            result.add(new ActionInfo("submit", "提交", "提交设备变动申请", false));
        if (canApply
                && CANCELLABLE.contains(change.status())
                && (!"SCRAP".equals(change.changeType())
                        || !"APPROVED".equals(change.status())
                        || canWriteEquipment(actor, change.equipmentId())))
            result.add(new ActionInfo("cancel", "撤销", "撤销设备变动申请", true));
        if (canExecute
                && "APPROVED".equals(change.status())
                && (!Set.of("SEAL", "UNSEAL", "INSTALL", "REMOVE", "TRANSFER", "SCRAP")
                                .contains(change.changeType())
                        || canWriteEquipment(actor, change.equipmentId())))
            result.add(new ActionInfo("execute", "执行", "执行设备变动申请", false));
        return List.copyOf(result);
    }

    private boolean canWriteEquipment(UUID actor, UUID equipmentId) {
        var providers =
                ownership.stream().filter(owner -> "EQUIPMENT".equals(owner.docType())).toList();
        check(actor);
        if (providers.size() != 1) return false;
        var before = scopes.scopeOf(actor, "EQUIPMENT", true);
        var document = providers.getFirst().scopeOf(equipmentId);
        var after = scopes.scopeOf(actor, "EQUIPMENT", true);
        check(actor);
        for (var scope : Arrays.asList(before, after)) {
            if (scope == null
                    || !actor.equals(scope.userId())
                    || !"EQUIPMENT".equals(scope.docType()))
                throw new BizException(CommonErrors.ACCESS_DENIED);
            if (document.isEmpty() || !scope.includesDocument(equipmentId, document.get(), true))
                return false;
        }
        boolean unchanged = document.equals(providers.getFirst().scopeOf(equipmentId));
        check(actor);
        return unchanged;
    }

    private void check(UUID actor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || !actor.equals(user.userId())) throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
