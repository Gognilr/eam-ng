package com.plant.eam.iam.security;

import com.plant.eam.common.api.BizException;
import com.plant.eam.iam.domain.IamErrors;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class TerminalContextAccess {

    private TerminalContextAccess() {}

    public static TerminalContext current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getDetails() instanceof TerminalContext value)
            return value;
        throw new BizException(IamErrors.DEVICE_CERT_INVALID);
    }
}
