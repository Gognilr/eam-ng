package com.plant.eam.config.app;

import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

record ConfigActor(UUID id, String name) {
    static ConfigActor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        if (authentication.getPrincipal() instanceof UserPrincipal principal) {
            return new ConfigActor(principal.userId(), principal.getUsername());
        }
        return new ConfigActor(null, authentication.getName());
    }
}
