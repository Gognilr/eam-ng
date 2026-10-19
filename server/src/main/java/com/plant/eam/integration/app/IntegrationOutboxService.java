package com.plant.eam.integration.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.integration.api.IntegrationActionCommand;
import com.plant.eam.integration.api.IntegrationDeliveryResult;
import com.plant.eam.integration.api.IntegrationEnqueueCommand;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationMessage;
import com.plant.eam.integration.api.IntegrationOutboxView;
import com.plant.eam.integration.domain.IntegrationErrors;
import com.plant.eam.integration.spi.IntegrationMessageHandler;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class IntegrationOutboxService implements com.plant.eam.integration.api.IntegrationGateway {

    private static final int MAX_BATCH = 100;
    private static final int MAX_INTEGRATION_CODE_LENGTH = 40;
    private static final int MAX_MESSAGE_TYPE_LENGTH = 64;
    private static final int MAX_BUSINESS_KEY_LENGTH = 100;
    private static final int MAX_DOCUMENT_TYPE_LENGTH = 40;

    private final IntegrationOutboxStore store;
    private final IntegrationCatalog catalog;
    private final IntegrationExecutionContextService contextService;
    private final IntegrationParameterService parameters;
    private final IntegrationStatusService statusService;
    private final IntegrationLogService logService;
    private final IntegrationJsonRedactor redactor;
    private final AuditApi auditApi;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final Map<MessageHandlerKey, IntegrationMessageHandler> handlers;

    IntegrationOutboxService(
            IntegrationOutboxStore store,
            IntegrationCatalog catalog,
            IntegrationExecutionContextService contextService,
            IntegrationParameterService parameters,
            IntegrationStatusService statusService,
            IntegrationLogService logService,
            IntegrationJsonRedactor redactor,
            AuditApi auditApi,
            Clock clock,
            ObjectMapper objectMapper,
            List<IntegrationMessageHandler> handlers) {
        this.store = store;
        this.catalog = catalog;
        this.contextService = contextService;
        this.parameters = parameters;
        this.statusService = statusService;
        this.logService = logService;
        this.redactor = redactor;
        this.auditApi = auditApi;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.handlers =
                handlers.stream()
                        .collect(
                                Collectors.toMap(
                                        handler ->
                                                new MessageHandlerKey(
                                                        handler.integrationCode(),
                                                        handler.messageType()),
                                        Function.identity(),
                                        (first, second) -> {
                                            throw new IllegalStateException(
                                                    "集成消息处理器重复："
                                                            + first.integrationCode()
                                                            + "/"
                                                            + first.messageType());
                                        }));
    }

    @Override
    @Transactional
    public UUID enqueue(IntegrationEnqueueCommand command) {
        if (command == null
                || isBlank(command.integrationCode())
                || isBlank(command.messageType())
                || isBlank(command.businessKey())
                || command.payload() == null
                || command.payload().isNull()
                || command.integrationCode().length() > MAX_INTEGRATION_CODE_LENGTH
                || command.messageType().length() > MAX_MESSAGE_TYPE_LENGTH
                || command.businessKey().length() > MAX_BUSINESS_KEY_LENGTH
                || command.docType() != null
                        && command.docType().length() > MAX_DOCUMENT_TYPE_LENGTH
                || (command.docType() == null) != (command.docId() == null)
                || redactor.hasSecretKey(command.payload())) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
        if (catalog.find(command.integrationCode()) == null) {
            throw new BizException(IntegrationErrors.CONFIGURATION_NOT_FOUND);
        }
        UUID operatorId = currentOperatorIdOrNull();
        return store.enqueue(
                command.integrationCode(),
                command.messageType(),
                command.businessKey(),
                command.payload(),
                command.docType(),
                command.docId(),
                operatorId);
    }

    @Transactional(readOnly = true)
    public List<IntegrationOutboxView> list(String status) {
        if (status != null
                && !List.of("PENDING", "SENDING", "SENT", "FAILED", "DEAD", "ABANDONED")
                        .contains(status)) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
        return store.list(status);
    }

    @Transactional
    public void retry(UUID id, IntegrationActionCommand command, UUID operatorId) {
        requireOperator(operatorId);
        if (command == null) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        JsonNode payload = command.payload();
        if (payload != null && (payload.isNull() || redactor.hasSecretKey(payload))) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
        store.retry(id, command.version(), payload, operatorId);
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        "INTEGRATION_OUTBOX_RETRY",
                        "integration",
                        null,
                        null,
                        operatorId,
                        null,
                        "集成死信已重新排队",
                        new OutboxActionAuditDetail(id, command.reason(), payload != null)));
    }

    @Transactional
    public void abandon(UUID id, IntegrationActionCommand command, UUID operatorId) {
        requireOperator(operatorId);
        if (command == null || command.payload() != null) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        store.abandon(id, command.version(), operatorId);
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        "INTEGRATION_OUTBOX_ABANDON",
                        "integration",
                        null,
                        null,
                        operatorId,
                        null,
                        "集成消息已放弃",
                        new OutboxActionAuditDetail(id, command.reason(), false)));
    }

    public int deliverPending() {
        List<Integer> retryIntervals = parameters.retryIntervalsMinutes();
        OffsetDateTime now = OffsetDateTime.now(clock);
        store.recoverExpired(now.minusMinutes(parameters.sendingLeaseMinutes()), retryIntervals);

        int delivered = 0;
        for (int index = 0; index < MAX_BATCH; index++) {
            List<IntegrationOutboxStore.ClaimedMessage> claimed = store.claimNext();
            if (claimed.isEmpty()) {
                break;
            }
            deliver(claimed.getFirst(), retryIntervals);
            delivered++;
        }
        return delivered;
    }

    private void deliver(
            IntegrationOutboxStore.ClaimedMessage claimed, List<Integer> retryIntervals) {
        IntegrationMessage message = claimed.message();
        OffsetDateTime startedAt = OffsetDateTime.now(clock);
        JsonNode requestSummary =
                objectMapper
                        .createObjectNode()
                        .put("messageId", message.id().toString())
                        .put("messageType", message.messageType());
        IntegrationDeliveryResult result = null;
        boolean success = false;
        try {
            IntegrationMessageHandler handler =
                    handlers.get(
                            new MessageHandlerKey(
                                    message.integrationCode(), message.messageType()));
            if (handler == null) {
                throw new BizException(IntegrationErrors.INTEGRATION_ADAPTER_UNAVAILABLE);
            }
            IntegrationExecutionContext context = contextService.load(message.integrationCode());
            if (!context.enabled()) {
                store.releaseClaim(claimed);
                return;
            }
            result = handler.deliver(context, message);
            success = result != null && result.success();
        } catch (Exception exception) {
            success = false;
        }
        OffsetDateTime finishedAt = OffsetDateTime.now(clock);
        Duration duration = Duration.between(startedAt, finishedAt);
        JsonNode responseSummary =
                result == null ? null : redactor.redact(result.responseSummary());
        Integer httpStatus = result == null ? null : result.httpStatus();

        if (success) {
            store.markSent(claimed);
            statusService.recordSuccess(message.integrationCode());
        } else {
            int attempt = message.attempts();
            boolean dead = attempt > retryIntervals.size();
            OffsetDateTime nextAttempt =
                    dead ? finishedAt : finishedAt.plusMinutes(retryIntervals.get(attempt - 1));
            store.markFailed(claimed, dead ? "DEAD" : "FAILED", nextAttempt, "集成消息投递失败");
            statusService.recordFailure(message.integrationCode());
        }
        logService.record(
                message.integrationCode(),
                "OUT",
                "MESSAGE_DELIVERY",
                message.id(),
                requestSummary,
                responseSummary,
                httpStatus,
                duration,
                success,
                success ? null : "集成消息投递失败");
    }

    private UUID currentOperatorIdOrNull() {
        org.springframework.security.core.Authentication authentication =
                org.springframework.security.core.context.SecurityContextHolder.getContext()
                        .getAuthentication();
        if (authentication != null
                && authentication.getPrincipal()
                        instanceof com.plant.eam.common.security.UserPrincipal user) {
            return user.userId();
        }
        return null;
    }

    private static void requireOperator(UUID operatorId) {
        if (operatorId == null) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record MessageHandlerKey(String integrationCode, String messageType) {}

    private record OutboxActionAuditDetail(
            UUID messageId, String reason, boolean payloadReplaced) {}
}
