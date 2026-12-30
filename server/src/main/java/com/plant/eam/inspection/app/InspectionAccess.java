package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.domain.CheckRules;
import java.time.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
class InspectionAccess {
    private static final int LEAF_CLASS_LEVEL = 3;

    static final String STD = "inspection:std:edit",
            ROUTES = "inspection:route:edit",
            BIND = "inspection:nfc:bind",
            POINT = "INSP_CHECKPOINT",
            ROUTE = "INSP_ROUTE",
            GROUP = "INSP_OBJ_GROUP",
            CLASS = "ASSET_CLASS",
            EQUIP = "EQUIPMENT";
    final PermissionApi permissions;
    final UserScopeApi scopes;
    final DataScopeChecker checker;
    final AssetReferenceLockApi locks;
    final EquipmentApi equipment;
    private final ClassificationApi classes;
    private final AuditApi audit;
    private final MobileIdentityApi terminals;
    private final TerminalCapabilityApi capability;
    private final Clock clock;

    InspectionAccess(
            PermissionApi permissions,
            UserScopeApi scopes,
            DataScopeChecker checker,
            AssetReferenceLockApi locks,
            EquipmentApi equipment,
            ClassificationApi classes,
            AuditApi audit,
            MobileIdentityApi terminals,
            TerminalCapabilityApi capability,
            Clock clock) {
        this.permissions = permissions;
        this.scopes = scopes;
        this.checker = checker;
        this.locks = locks;
        this.equipment = equipment;
        this.classes = classes;
        this.audit = audit;
        this.terminals = terminals;
        this.capability = capability;
        this.clock = clock;
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException changed() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    static void written(int count) {
        if (count != 1) throw changed();
    }

    static void version(Object id, Integer value) {
        if ((id == null) != (value == null)) throw bad();
    }

    OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    UserPrincipal actor() {
        var a = SecurityContextHolder.getContext().getAuthentication();
        if (a == null
                || !a.isAuthenticated()
                || !(a.getPrincipal() instanceof UserPrincipal p)
                || p.userId() == null
                || p.mustChangePassword()) throw denied();
        return p;
    }

    UserPrincipal require(String permission) {
        var p = actor();
        if (!permissions.has(p.userId(), permission) || actor() != p) throw denied();
        return p;
    }

    UserPrincipal mobile() {
        var p = require(BIND);
        if (p.deviceId() == null
                || p.personId() == null
                || p.orgUnitId() == null
                || p.loginType() == null
                || "OFFLINE_PIN".equals(p.loginType())
                || !CheckRules.controlled(p.deviceKind(), p.deviceMode())
                || !terminals.currentUserWithinTerminalScope()) throw denied();
        var t = terminals.currentTerminal();
        if (!p.deviceId().equals(t.deviceId())
                || !p.deviceKind().equals(t.deviceKind())
                || !p.deviceMode().equals(t.mode())
                || !"ACTIVE".equals(t.status())
                || !capability.lockNfc()
                || actor() != p) throw denied();
        return p;
    }

    ScopeFilter scope(String type, boolean write) {
        var p = actor();
        var filter = scopes.scopeOf(p.userId(), type, write);
        if (!p.userId().equals(filter.userId()) || !type.equals(filter.docType()) || p != actor())
            throw denied();
        return filter;
    }

    void owner(String type, UUID owner, boolean write) {
        if (owner == null || !scope(type, write).includes(owner)) throw missing();
    }

    ClassificationRef classification(UUID id, boolean write, boolean enabled) {
        if (write) checker.requireWrite(CLASS, id);
        var c = write ? locks.lockClass(id, enabled) : classes.get(id);
        if (c.level() != LEAF_CLASS_LEVEL) throw CheckRules.invalid();
        if (write) checker.requireWrite(CLASS, id);
        return c;
    }

    EquipmentRef machine(UUID id, boolean write) {
        if (write) checker.requireWrite(EQUIP, id);
        var e = write ? locks.lockEquipment(id) : equipment.get(id);
        if (write) checker.requireWrite(EQUIP, id);
        return e;
    }

    static EquipmentChoice choice(EquipmentRef e) {
        return new EquipmentChoice(
                e.id(),
                e.equipCode(),
                e.name(),
                e.tagNo(),
                e.classId(),
                e.ownerOrgId(),
                e.useStatus(),
                e.version());
    }

    void record(String action, String type, UUID id, UserPrincipal user, Object detail) {
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "inspection." + action,
                                "inspection",
                                type,
                                id,
                                user == null ? null : user.userId(),
                                user == null ? null : user.getUsername(),
                                "INSP_TASK".equals(type)
                                        ? "巡检任务执行与判定"
                                        : "INSP_ANOMALY".equals(type) ? "巡检异常发现与处置" : "巡检配置变更",
                                detail))
                == null) throw new BizException(CommonErrors.INTERNAL_ERROR);
    }

    void guard(UserPrincipal user, String permission, Runnable verify) {
        Runnable check =
                () -> {
                    if (require(permission) != user) throw denied();
                    verify.run();
                    if (actor() != user) throw denied();
                };
        check.run();
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly) throw denied();
                        check.run();
                    }
                });
    }
}
