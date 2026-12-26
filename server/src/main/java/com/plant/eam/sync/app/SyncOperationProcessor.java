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
        SyncOperationHandler.Operation operation = operation(command);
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

        var prerequisites = binding.handler().prerequisiteOperationIds(operation);
        if (prerequisites == null
                || prerequisites.stream()
                        .anyMatch(
                                id ->
                                        id == null
                                                || logs.existing(id)
                                                        .filter(
                                                                r ->
                                                                        "APPLIED".equals(r.status())
                                                                                && user.userId()
                                                                                        .equals(
                                                                                                r
                                                                                                        .userId())
                                                                                && terminal.deviceId()
                                                                                        .equals(
                                                                                                r
                                                                                                        .deviceId()))
                                                        .isEmpty()))
            return result(command.opId(), "RETRY", null, "前置操作尚未确认生效");
        UUID attempt =
                logs.reserve(
                        command,
                        user.userId(),
                        terminal.deviceId(),
                        terminal.deviceKind(),
                        requestSha256,
                        user.loginType(),
                        receivedAt,
                        timeSuspect);
        SyncOperationHandler.Decision decision;
        try {
            decision =
                    binding.handler()
                                    instanceof
                                    com.plant.eam.common.module.BusinessReceiptHandler source
                            ? source.applyBound(context, operation, timeSuspect, requestSha256)
                            : binding.handler().apply(context, operation, timeSuspect);
        } catch (RuntimeException failure) {
            throw new PendingOperation(pending(command.opId()), failure);
        }
        if (decision == null || decision.status() == null)
            throw new PendingOperation(pending(command.opId()), null);
        if (decision.status() == SyncOperationHandler.Decision.Status.RETRY) {
            // 只有显式 RETRY 且回滚得到确认，才能再次使用原号。
            org.springframework.transaction.support.TransactionSynchronizationManager
                    .registerSynchronization(
                            new org.springframework.transaction.support
                                    .TransactionSynchronization() {
                                @Override
                                public void afterCompletion(int status) {
                                    if (status == STATUS_ROLLED_BACK)
                                        logs.rolledBack(
                                                command.opId(),
                                                attempt,
                                                user.userId(),
                                                OffsetDateTime.now(clock));
                                }
                            });
            throw new RetryOperation(
                    result(command.opId(), "RETRY", decision.code(), decision.message()));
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

    private static OperationResult pending(UUID op) {
        return new OperationResult(op.toString(), "PENDING_REVIEW", null, "处理结果待核实，请勿重复办理");
    }

    static final class PendingOperation extends RuntimeException {
        final OperationResult receipt;

        PendingOperation(OperationResult receipt, RuntimeException failure) {
            super(failure);
            this.receipt = receipt;
        }
    }

    static final class RetryOperation extends RuntimeException {
        private final OperationResult result;

        private RetryOperation(OperationResult result) {
            this.result = result;
        }

        OperationResult result() {
            return result;
        }
    }

    OperationResult existingResult(
            OperationCommand command, MobileTerminal terminal, String requestSha256) {
        SyncOperationLogRepository.ExistingOperation existing =
                logs.existing(command.opId()).orElse(null);
        if (existing == null) {
            var prior = logs.attempted(command.opId()).orElse(null);
            if (prior == null) return null;
            if (!prior.device().equals(terminal.deviceId())
                    || !prior.digest().equals(requestSha256))
                return result(
                        command.opId(),
                        "REJECTED",
                        SyncErrors.OPERATION_ID_REUSED.code(),
                        SyncErrors.OPERATION_ID_REUSED.message());
            var actor = authenticatedUser();
            if (actor == null
                    || !prior.actor().equals(actor.userId())
                    || !prior.device().equals(actor.deviceId())
                    || actor.loginType() == null
                    || !mobileIdentity.currentUserWithinTerminalScope())
                return result(
                        command.opId(),
                        "REJECTED",
                        SyncErrors.DEVICE_SCOPE_UNAVAILABLE.code(),
                        SyncErrors.DEVICE_SCOPE_UNAVAILABLE.message());
            if (prior.retry()) return null;
            return pending(command.opId());
        }
        if (terminal.deviceId().equals(existing.deviceId())
                && requestSha256.equals(existing.requestSha256())) {
            // Q-633：相同终端可能已经换人。历史详情必须重新核对原操作人和当前对象范围。
            UserPrincipal actor = authenticatedUser();
            OperationResult hidden = result(command.opId(), "DUPLICATE", null, null);
            if (actor == null
                    || actor.loginType() == null
                    || !terminal.deviceId().equals(actor.deviceId())
                    || existing.userId() == null
                    || !existing.userId().equals(actor.userId())
                    || !mobileIdentity.currentUserWithinTerminalScope()) return hidden;
            try {
                var handler =
                        providers
                                .operation(command.operationCode(), terminal.deviceKind())
                                .handler();
                var scope = handler.validateScope(context(actor, terminal), operation(command));
                if (scope == null || !scope.allowed()) return hidden;
            } catch (BizException denied) {
                return hidden;
            }
            return new OperationResult(
                    command.opId().toString(),
                    "DUPLICATE",
                    existing.code(),
                    existing.message(),
                    existing.status());
        }
        return result(
                command.opId(),
                "REJECTED",
                SyncErrors.OPERATION_ID_REUSED.code(),
                SyncErrors.OPERATION_ID_REUSED.message());
    }

    private static SyncOperationHandler.Operation operation(OperationCommand command) {
        return new SyncOperationHandler.Operation(
                command.opId(),
                command.sequence(),
                command.operationCode(),
                command.entityId(),
                command.payload(),
                command.fileIds(),
                command.deviceTime());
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
        return authentication != null
                        && authentication.isAuthenticated()
                        && authentication.getPrincipal() instanceof UserPrincipal user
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
