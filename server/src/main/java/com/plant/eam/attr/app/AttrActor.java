package com.plant.eam.attr.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

record AttrActor(UUID id, String name) {

    static AttrActor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        if (authentication.getPrincipal() instanceof UserPrincipal principal) {
            return new AttrActor(principal.userId(), principal.getUsername());
        }
        return new AttrActor(null, authentication.getName());
    }

    static AttrActor currentOr(UUID fallbackId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated()) {
            if (authentication.getPrincipal() instanceof UserPrincipal principal) {
                return new AttrActor(principal.userId(), principal.getUsername());
            }
            return new AttrActor(fallbackId, authentication.getName());
        }
        return new AttrActor(fallbackId, null);
    }
}
