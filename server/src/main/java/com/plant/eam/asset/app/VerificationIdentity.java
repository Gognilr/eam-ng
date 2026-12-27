package com.plant.eam.asset.app;

import static com.plant.eam.asset.app.VerificationAccess.*;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.*;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** 06 §1、P4 §6。只接受受信现场终端的在线登录人，owner 仅用于比对。 */
@Component
class VerificationIdentity {
    static final Set<String> KINDS = Set.of("EX_PHONE", "EX_PAD");

    record Actor(UUID id, UUID device, String owner) {}

    private final MobileIdentityApi terminals;
    private final CurrentUserApi users;
    private final VerificationAccess access;

    VerificationIdentity(
            MobileIdentityApi terminals, CurrentUserApi users, VerificationAccess access) {
        this.terminals = terminals;
        this.users = users;
        this.access = access;
    }

    private static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    UUID web() {
        var user = users.current();
        if (user.deviceId() != null || !access.has(user.id(), REVIEW)) throw denied();
        return user.id();
    }

    Actor mobile(SyncExecutionContext context) {
        var user = users.current();
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (user.deviceId() == null
                || auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || !user.id().equals(p.userId())
                || !user.deviceId().equals(p.deviceId())
                || user.personId() == null
                || user.orgUnitId() == null
                || user.loginType() == null
                || "OFFLINE_PIN".equals(user.loginType())
                || !access.has(user.id(), SUBMIT)
                || !terminals.currentUserWithinTerminalScope()) throw denied();
        var device = terminals.currentTerminal();
        if (!user.deviceId().equals(device.deviceId())
                || device.deviceNo() == null
                || device.deviceNo().isBlank()
                || !"ACTIVE".equals(device.status())
                || !KINDS.contains(device.deviceKind())
                || !device.deviceKind().equals(user.deviceKind())
                || !device.mode().equals(user.deviceMode())
                || !("SHARED".equals(device.mode())
                        || "PERSONAL".equals(device.mode())
                                && "EX_PHONE".equals(device.deviceKind()))) throw denied();
        if (context != null
                && !context.equals(
                        new SyncExecutionContext(
                                user.id(),
                                user.personId(),
                                user.orgUnitId(),
                                device.deviceId(),
                                device.ownerOrgId(),
                                device.ownerUserId(),
                                user.loginType(),
                                device.deviceKind(),
                                device.mode()))) throw denied();
        return new Actor(user.id(), device.deviceId(), user.id() + "|" + device.deviceNo());
    }
}
