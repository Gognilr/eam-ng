package com.plant.eam.sync.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationResult;
import com.plant.eam.sync.domain.SyncErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists a final rejection after an operation transaction has rolled back. */
@Service
public class SyncOperationFailureRecorder {

    private final SyncOperationLogRepository logs;
    private final Clock clock;

    public SyncOperationFailureRecorder(SyncOperationLogRepository logs, Clock clock) {
        this.logs = logs;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public OperationResult recordFailure(
            OperationCommand command,
            MobileTerminal terminal,
            String requestSha256,
            int maxClockSkewMinutes,
            BizException failure) {
        logs.lock(command.opId());
        SyncOperationLogRepository.ExistingOperation existing =
                logs.existing(command.opId()).orElse(null);
        if (existing != null) {
            if (terminal.deviceId().equals(existing.deviceId())
                    && requestSha256.equals(existing.requestSha256())) {
                return new OperationResult(command.opId().toString(), "DUPLICATE", null, null);
            }
            return new OperationResult(
                    command.opId().toString(),
                    "REJECTED",
                    SyncErrors.OPERATION_ID_REUSED.code(),
                    SyncErrors.OPERATION_ID_REUSED.message());
        }

        OffsetDateTime receivedAt = OffsetDateTime.now(clock);
        UserPrincipal user = authenticatedUser();
        String authMethod =
                user == null || user.loginType() == null ? "UNPROVEN" : user.loginType();
        boolean timeSuspect =
                command.deviceTime().isAfter(receivedAt.plusMinutes(maxClockSkewMinutes));
        String code = failure.code();
        String message = failure.getMessage();
        logs.insertFinal(
                command,
                terminal.deviceId(),
                user == null ? null : user.userId(),
                requestSha256,
                authMethod,
                receivedAt,
                timeSuspect,
                "REJECTED",
                code,
                message);
        return new OperationResult(command.opId().toString(), "REJECTED", code, message);
    }

    private static UserPrincipal authenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UserPrincipal user
                ? user
                : null;
    }
}
