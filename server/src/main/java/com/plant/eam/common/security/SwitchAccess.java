package com.plant.eam.common.security;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

@Component
public class SwitchAccess {
    private final ObjectProvider<AuthorityProvider> live;

    public SwitchAccess(ObjectProvider<AuthorityProvider> live) {
        this.live = live;
    }

    public UUID require(String permission) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal p)
                || p.deviceId() != null
                || p.mustChangePassword()
                || auth.getAuthorities().stream()
                        .noneMatch(a -> permission.equals(a.getAuthority()))
                || !live.getObject().snapshot(p.userId()).permissions().contains(permission))
            throw new BizException(CommonErrors.ACCESS_DENIED);
        return p.userId();
    }

    public void recheck(UUID actor, String permission) {
        if (!require(permission).equals(actor)) throw new BizException(CommonErrors.ACCESS_DENIED);
    }
}
