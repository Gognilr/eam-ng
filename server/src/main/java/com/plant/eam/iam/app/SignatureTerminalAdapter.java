package com.plant.eam.iam.app;

import com.plant.eam.audit.spi.SignatureTerminalPort;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.domain.IamErrors;
import com.plant.eam.iam.security.TerminalContext;
import com.plant.eam.iam.security.TerminalContextAccess;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** IAM 实现 audit 所有的终端签名复核 SPI。 */
@Component
class SignatureTerminalAdapter implements SignatureTerminalPort {

    private final SignatureReauthenticationService reauthentication;

    SignatureTerminalAdapter(SignatureReauthenticationService reauthentication) {
        this.reauthentication = reauthentication;
    }

    @Override
    public UUID verifyCurrentUser(String method, String credential, UUID userId) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserPrincipal actor)
                || actor.userId() == null) {
            throw rejected(method, null);
        }

        TerminalContext terminal = null;
        try {
            terminal = TerminalContextAccess.current();
        } catch (BizException exception) {
            throw rejected(method, actor.userId());
        }
        if (userId == null
                || !userId.equals(actor.userId())
                || actor.deviceId() == null
                || terminal.deviceId() == null
                || !Objects.equals(actor.deviceMode(), terminal.mode())
                || !Objects.equals(actor.deviceKind(), terminal.deviceKind())
                || !Objects.equals(actor.deviceId(), terminal.deviceId())) {
            throw rejected(method, actor.userId());
        }

        if (!reauthentication.verify(
                method, credential, actor.userId(), actor.deviceId(), terminal)) {
            throw new BizException(IamErrors.QUICK_LOGIN_REJECTED);
        }
        return terminal.deviceId();
    }

    private BizException rejected(String method, UUID actorId) {
        reauthentication.recordFailure(method, actorId);
        return new BizException(IamErrors.QUICK_LOGIN_REJECTED);
    }
}
