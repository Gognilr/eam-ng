package com.plant.eam.sync.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.SyncExecutionContext;
import com.plant.eam.common.module.SyncOperationHandler;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.iam.api.MobileIdentityApi;
import com.plant.eam.iam.api.MobileIdentityApi.MobileTerminal;
import com.plant.eam.sync.app.SyncContracts.OperationCommand;
import com.plant.eam.sync.app.SyncContracts.OperationResult;
import com.plant.eam.sync.app.SyncProviderRegistry.OperationBinding;
import com.plant.eam.sync.domain.SyncErrors;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

@Service
public class SyncOperationProcessor {

    private final SyncOperationLogRepository logs;
    private final SyncProviderRegistry providers;
    private final MobileIdentityApi mobileIdentity;
    private final Clock clock;

    public SyncOperationProcessor(
            SyncOperationLogRepository logs,
            SyncProviderRegistry providers,
            MobileIdentityApi mobileIdentity,
            Clock clock) {
        this.logs = logs;
        this.providers = providers;
        this.mobileIdentity = mobileIdentity;
        this.clock = clock;
    }

    @Transactional
    public OperationResult process(
            OperationCommand command,
            MobileTerminal terminal,
            String requestSha256,
            int maxClockSkewMinutes) {
        logs.lock(command.opId());
        OperationResult existing = existingResult(command, terminal, requestSha256);
        if (existing != null) return existing;

        OffsetDateTime receivedAt = OffsetDateTime.now(clock);
        UserPrincipal user = authenticatedUser();
        if (user == null
                || user.deviceId() == null
                || !terminal.deviceId().equals(user.deviceId())
                || user.loginType() == null) {
            return reject(
                    command,
                    terminal,
                    null,
                    requestSha256,
                    "UNPROVEN",
                    receivedAt,
                    false,
                    SyncErrors.OFFLINE_IDENTITY_UNPROVEN.code(),
                    SyncErrors.OFFLINE_IDENTITY_UNPROVEN.message());
        }
        if (!mobileIdentity.currentUserWithinTerminalScope()) {
            return reject(
                    command,
                    terminal,
                    user,
                    requestSha256,
                    user.loginType(),
                    receivedAt,
                    false,
                    SyncErrors.DEVICE_SCOPE_UNAVAILABLE.code(),
                    SyncErrors.DEVICE_SCOPE_UNAVAILABLE.message());
        }

        OffsetDateTime earliestOnlineTime = receivedAt.minusMinutes(maxClockSkewMinutes);
        if (command.deviceTime().isBefore(earliestOnlineTime)) {
            return reject(
                    command,
                    terminal,
                    user,
                    requestSha256,
                    user.loginType(),
                    receivedAt,
                    false,
                    SyncErrors.OFFLINE_IDENTITY_UNPROVEN.code(),
                    SyncErrors.OFFLINE_IDENTITY_UNPROVEN.message());
        }
        boolean timeSuspect =
                command.deviceTime().isAfter(receivedAt.plusMinutes(maxClockSkewMinutes));

        OperationBinding binding;
        try {
            binding = providers.operation(command.operationCode(), terminal.deviceKind());
        } catch (BizException exception) {
            return reject(
                    command,
                    terminal,
                    user,
                    requestSha256,
                    user.loginType(),
                    receivedAt,
                    timeSuspect,
                    exception.code(),
                    exception.getMessage());
        }

        SyncExecutionContext context = context(user, terminal);
        SyncOperationHandler.Operation operation =
                new SyncOperationHandler.Operation(
                        command.opId(),
                        command.sequence(),
                        command.operationCode(),
                        command.entityId(),
                        command.payload(),
                        command.fileIds(),
                        command.deviceTime());
        SyncOperationHandler.ScopeDecision scope;
        try {
            scope = binding.handler().validateScope(context, operation);
        } catch (BizException exception) {
            return reject(
                    command,
                    terminal,
                    user,
                    requestSha256,
                    user.loginType(),
                    receivedAt,
                    timeSuspect,
                    exception.code(),
                    exception.getMessage());
        }
        if (scope == null) {
            throw new BizException(SyncErrors.DEVICE_SCOPE_UNAVAILABLE);
        }
        if (!scope.allowed()) {
            return reject(
                    command,
                    terminal,
                    user,
                    requestSha256,
                    user.loginType(),
                    receivedAt,
                    timeSuspect,
                    scope.code() == null
                            ? SyncErrors.DEVICE_SCOPE_UNAVAILABLE.code()
                            : scope.code(),
                    scope.message() == null
                            ? SyncErrors.DEVICE_SCOPE_UNAVAILABLE.message()
                            : scope.message());
        }

        SyncOperationHandler.Decision decision =
                binding.handler().apply(context, operation, timeSuspect);
        if (decision == null) {
            throw new BizException(SyncErrors.OPERATION_HANDLER_UNAVAILABLE);
        }
        if (decision.status() == SyncOperationHandler.Decision.Status.RETRY) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            return result(command.opId(), "RETRY", decision.code(), decision.message());
        }
        String status = decision.status().name();
        logs.insertFinal(
                command,
                terminal.deviceId(),
                user.userId(),
                requestSha256,
                user.loginType(),
                receivedAt,
                timeSuspect,
                status,
                decision.code(),
                decision.message());
        return result(command.opId(), status, decision.code(), decision.message());
    }

    private OperationResult existingResult(
            OperationCommand command, MobileTerminal terminal, String requestSha256) {
        SyncOperationLogRepository.ExistingOperation existing =
                logs.existing(command.opId()).orElse(null);
        if (existing == null) return null;
        if (terminal.deviceId().equals(existing.deviceId())
                && requestSha256.equals(existing.requestSha256())) {
            return result(command.opId(), "DUPLICATE", existing.code(), existing.message());
        }
        return result(
                command.opId(),
                "REJECTED",
                SyncErrors.OPERATION_ID_REUSED.code(),
                SyncErrors.OPERATION_ID_REUSED.message());
    }

    private OperationResult reject(
            OperationCommand command,
            MobileTerminal terminal,
            UserPrincipal user,
            String requestSha256,
            String authMethod,
            OffsetDateTime receivedAt,
            boolean timeSuspect,
            String code,
            String message) {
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
        return result(command.opId(), "REJECTED", code, message);
    }

    private static UserPrincipal authenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UserPrincipal user
                ? user
                : null;
    }

    private static SyncExecutionContext context(UserPrincipal user, MobileTerminal terminal) {
        return new SyncExecutionContext(
                user.userId(),
                user.personId(),
                user.orgUnitId(),
                terminal.deviceId(),
                terminal.ownerOrgId(),
                terminal.ownerUserId(),
                user.loginType(),
                terminal.deviceKind(),
                terminal.mode());
    }

    private static OperationResult result(UUID opId, String status, String code, String message) {
        return new OperationResult(opId.toString(), status, code, message);
    }
}
