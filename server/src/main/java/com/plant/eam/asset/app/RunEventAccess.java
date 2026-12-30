package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 锁前和返回前均通过台账校验 READ，写事务复用设备守卫的唯一拥有方和同一授权三维 WRITE。 */
@Component
class RunEventAccess {
    private static final String RECORD = "asset:run-event:record";
    private final EquipmentApi equipment;
    private final EquipmentStatusWriteGuard guard;
    private final PermissionApi permissions;
    private final UserScopeApi scopes;
    private final List<DocScopeApi> owners;

    RunEventAccess(
            EquipmentApi equipment,
            EquipmentStatusWriteGuard guard,
            PermissionApi permissions,
            UserScopeApi scopes,
            List<DocScopeApi> owners) {
        this.equipment = equipment;
        this.guard = guard;
        this.permissions = permissions;
        this.scopes = scopes;
        this.owners = owners;
    }

    record Access(UserPrincipal actor, EquipmentRef parent, boolean writable) {}

    UserPrincipal actor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal user)
                || user.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        return user;
    }

    Access read(UUID equipmentId) {
        var user = actor();
        if (owners.stream().filter(o -> "EQUIPMENT".equals(o.docType())).count() != 1)
            throw denied();
        var parent = equipment.get(equipmentId);
        if (parent == null || !parent.id().equals(equipmentId)) throw missing();
        var writable = permissions.has(user.userId(), RECORD) && covers(user.userId(), parent);
        if (actor() != user) throw denied();
        return new Access(user, parent, writable);
    }

    /** P4 重放只核本人当下权限和对象归属，不能用已变化的版本拒绝原操作的回执。 */
    void requireMobileScope(UUID id) {
        var user = actor();
        var actorId = user.userId();
        if (!permissions.has(actorId, "asset:equipment:view") || !permissions.has(actorId, RECORD))
            throw denied();
        var matches = owners.stream().filter(o -> "EQUIPMENT".equals(o.docType())).toList();
        if (matches.size() != 1) throw denied();
        var actual = matches.getFirst().scopeOf(id).orElseThrow(RunEventAccess::missing);
        for (boolean write : List.of(false, true)) {
            var scope = scopes.scopeOf(actorId, "EQUIPMENT", write);
            if (scope == null
                    || !actorId.equals(scope.userId())
                    || !"EQUIPMENT".equals(scope.docType())
                    || !scope.includesDocument(id, actual, write)) throw missing();
        }
        if (actor() != user) throw denied();
    }

    private boolean covers(UUID user, EquipmentRef parent) {
        var scope = scopes.scopeOf(user, "EQUIPMENT", true);
        var actual =
                new DocumentScope(
                        parent.ownerOrgId() == null ? Set.of() : Set.of(parent.ownerOrgId()),
                        parent.specialtyCode(),
                        parent.domainCode(),
                        true,
                        true,
                        true);
        return scope != null
                && user.equals(scope.userId())
                && "EQUIPMENT".equals(scope.docType())
                && scope.includesDocument(parent.id(), actual, true);
    }

    Access lock(UUID id) {
        var user = actor();
        equipment.get(id);
        var held = guard.lockForRunEvent(id);
        var current = read(id);
        if (user != current.actor() || !user.userId().equals(held.actorId())) throw denied();
        if (!current.writable() || !held.equipment().equals(current.parent())) throw missing();
        return current;
    }

    void unchanged(Access expected) {
        if (!expected.equals(read(expected.parent().id()))) throw missing();
    }

    static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }
}
