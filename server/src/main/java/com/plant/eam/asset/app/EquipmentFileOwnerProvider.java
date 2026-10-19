package com.plant.eam.asset.app;

import com.plant.eam.authz.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.file.spi.BusinessFileOwnerProvider;
import java.util.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

@Component
@NoDataScope(reason = "Q-518/531：设备文件继承view/当前EQUIPMENT READ，纯探测不调用抛异常的查询代理；写回执沿edit/WRITE父锁")
public class EquipmentFileOwnerProvider implements BusinessFileOwnerProvider {
    private final PermissionApi permissions;
    private final DataScopeChecker scopes;
    private final EquipmentStatusWriteGuard guard;
    private final List<DocScopeApi> ownership;

    public EquipmentFileOwnerProvider(
            PermissionApi permissions,
            DataScopeChecker scopes,
            EquipmentStatusWriteGuard guard,
            List<DocScopeApi> ownership) {
        this.permissions = permissions;
        this.scopes = scopes;
        this.guard = guard;
        this.ownership = List.copyOf(ownership);
    }

    @Override
    public String docType() {
        return "EQUIPMENT";
    }

    @Override
    public boolean canRead(UUID actor, UUID id) {
        if (id == null || !readableActor(actor)) return false;
        int matches = 0;
        for (var provider : ownership) {
            if ("EQUIPMENT".equals(provider.docType())) matches++;
            if (!actor.equals(currentActor())) return false;
        }
        return matches == 1 && scopes.canRead("EQUIPMENT", id) && readableActor(actor);
    }

    boolean readableActor(UUID actor) {
        return actor != null
                && actor.equals(currentActor())
                && permissions.has(actor, "asset:equipment:view")
                && actor.equals(currentActor());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requireWrite(UUID actor, UUID id) {
        requireActor(actor);
        var receipt = guard.lockForAttachment(id);
        requireActor(actor);
        if (!actor.equals(receipt.actorId())) throw new BizException(CommonErrors.ACCESS_DENIED);
        return actor;
    }

    static void requireActor(UUID expected) {
        UUID current = currentActor();
        if (current == null) throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (!current.equals(expected)) throw new BizException(CommonErrors.ACCESS_DENIED);
    }

    static UUID currentActor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null
                        && auth.isAuthenticated()
                        && auth.getPrincipal() instanceof UserPrincipal user
                ? user.userId()
                : null;
    }
}
