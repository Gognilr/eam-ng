package com.plant.eam.integration.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.integration.api.IntegrationActionCommand;
import com.plant.eam.integration.api.IntegrationReconciliationRecorded;
import com.plant.eam.integration.api.IntegrationReconciliationResult;
import com.plant.eam.integration.spi.Reconciler;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

@Service
public class IntegrationReconciliationService {

    private final JdbcTemplate jdbcTemplate;
    private final IntegrationReconciliationStore store;
    private final IntegrationExecutionContextService contextService;
    private final IntegrationLogService logService;
    private final IntegrationStatusService statusService;
    private final IntegrationJsonRedactor redactor;
    private final ApplicationEventPublisher eventPublisher;
    private final AuditApi auditApi;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final MapByCode<Reconciler> reconcilers;

    public IntegrationReconciliationService(
            JdbcTemplate jdbcTemplate,
            IntegrationReconciliationStore store,
            IntegrationExecutionContextService contextService,
            IntegrationLogService logService,
            IntegrationStatusService statusService,
            IntegrationJsonRedactor redactor,
            ApplicationEventPublisher eventPublisher,
            AuditApi auditApi,
            Clock clock,
            ObjectMapper objectMapper,
            List<Reconciler> reconcilers) {
        this.jdbcTemplate = jdbcTemplate;
        this.store = store;
        this.contextService = contextService;
        this.logService = logService;
        this.statusService = statusService;
        this.redactor = redactor;
        this.eventPublisher = eventPublisher;
        this.auditApi = auditApi;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.reconcilers =
                new MapByCode<>(
                        reconcilers, Reconciler::integrationCode, code -> "集成对账器重复：" + code);
    }

    public int runScheduled() {
        List<String> enabledCodes =
                jdbcTemplate.queryForList(
                        "select code from sys.itg_config where enabled = true and status <> 'DOWN' order by code",
                        String.class);
        int runs = 0;
        for (String code : enabledCodes) {
            Reconciler reconciler = reconcilers.get(code);
            if (reconciler == null) {
                continue;
            }
            OffsetDateTime startedAt = OffsetDateTime.now(clock);
            String status;
            ArrayNode differences = objectMapper.createArrayNode();
            String error = null;
            try {
                IntegrationReconciliationResult result =
                        reconciler.reconcile(contextService.load(code));
                for (JsonNode difference : result.differences()) {
                    differences.add(redactor.redact(difference));
                }
                status = differences.isEmpty() ? "OK" : "DIFF";
            } catch (Exception exception) {
                status = "FAILED";
                error = "集成对账失败";
            }
            OffsetDateTime finishedAt = OffsetDateTime.now(clock);
            UUID runId = store.record(code, startedAt, status, differences.size(), differences);
            if ("FAILED".equals(status)) {
                statusService.recordFailure(code);
            } else {
                statusService.recordSuccess(code);
            }
            JsonNode summary =
                    objectMapper
                            .createObjectNode()
                            .put("status", status)
                            .put("differenceCount", differences.size());
            logService.record(
                    code,
                    "OUT",
                    "RECONCILIATION",
                    null,
                    null,
                    summary,
                    null,
                    Duration.between(startedAt, finishedAt),
                    "OK".equals(status),
                    error);
            eventPublisher.publishEvent(
                    new IntegrationReconciliationRecorded(
                            runId, code, status, differences.size(), finishedAt));
            runs++;
        }
        return runs;
    }

    @Transactional(readOnly = true)
    public List<com.plant.eam.integration.api.IntegrationReconRunView> list() {
        return store.list();
    }

    @Transactional
    public void resolve(UUID id, IntegrationActionCommand command, UUID operatorId) {
        if (operatorId == null) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        if (command == null || command.payload() != null) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        store.resolve(id, command.version(), operatorId);
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        "INTEGRATION_RECONCILIATION_RESOLVE",
                        "integration",
                        null,
                        null,
                        operatorId,
                        null,
                        "集成对账差异已处理",
                        new ReconResolveAuditDetail(id, command.reason())));
    }

    private record ReconResolveAuditDetail(UUID runId, String reason) {}

    private record MapByCode<T>(java.util.Map<String, T> values) {

        private MapByCode(
                List<T> providers,
                Function<T, String> code,
                Function<String, String> duplicateMessage) {
            this(
                    providers.stream()
                            .collect(
                                    Collectors.toMap(
                                            code,
                                            Function.identity(),
                                            (first, second) -> {
                                                throw new IllegalStateException(
                                                        duplicateMessage.apply(code.apply(first)));
                                            })));
        }

        T get(String code) {
            return values.get(code);
        }
    }
}
