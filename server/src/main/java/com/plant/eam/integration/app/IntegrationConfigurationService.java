package com.plant.eam.integration.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SecretEnvelopeApi;
import com.plant.eam.integration.api.IntegrationConfigCommand;
import com.plant.eam.integration.api.IntegrationConfigView;
import com.plant.eam.integration.api.IntegrationConnectionResult;
import com.plant.eam.integration.api.IntegrationExecutionContext;
import com.plant.eam.integration.api.IntegrationTestView;
import com.plant.eam.integration.domain.IntegrationErrors;
import com.plant.eam.integration.spi.ConnectionTester;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class IntegrationConfigurationService
        implements com.plant.eam.integration.api.IntegrationOperationsApi, com.plant.eam.integration.api.IntegrationModeApi {
    public Mode mode(String code){
        return jdbcTemplate.query("select enabled,mode,status from sys.itg_config where code=?",
            (r,n)->new Mode(r.getBoolean(1),r.getString(2),r.getString(3)),code)
            .stream().findFirst().orElse(new Mode(false,"NONE","DISABLED"));
    }

    private final JdbcTemplate jdbcTemplate;
    private final IntegrationLogService logService;
    private final ObjectMapper objectMapper;
    private final SecretEnvelopeApi secretEnvelopeApi;
    private final IntegrationExecutionContextService contextService;
    private final IntegrationCatalog catalog;
    private final IntegrationJsonRedactor redactor;
    private final IntegrationStatusService statusService;
    private final AuditApi auditApi;
    private final Clock clock;
    private final Map<String, ConnectionTester> testers;

    public IntegrationConfigurationService(
            JdbcTemplate jdbcTemplate,
            IntegrationLogService logService,
            ObjectMapper objectMapper,
            SecretEnvelopeApi secretEnvelopeApi,
            IntegrationExecutionContextService contextService,
            IntegrationCatalog catalog,
            IntegrationJsonRedactor redactor,
            IntegrationStatusService statusService,
            AuditApi auditApi,
            Clock clock,
            List<ConnectionTester> connectionTesters) {
        this.jdbcTemplate = jdbcTemplate;
        this.logService = logService;
        this.objectMapper = objectMapper;
        this.secretEnvelopeApi = secretEnvelopeApi;
        this.contextService = contextService;
        this.catalog = catalog;
        this.redactor = redactor;
        this.statusService = statusService;
        this.auditApi = auditApi;
        this.clock = clock;
        this.testers =
                connectionTesters.stream()
                        .collect(
                                Collectors.toMap(
                                        ConnectionTester::integrationCode,
                                        Function.identity(),
                                        (first, second) -> {
                                            throw new IllegalStateException(
                                                    "集成连接测试器重复：" + first.integrationCode());
                                        }));
    }

    @Override
    public List<com.plant.eam.integration.api.IntegrationOperationsApi.State> operationalStates() {
        return jdbcTemplate.query(
                "select code,name,enabled,status,consecutive_failures,last_success_at,last_failure_at from sys.itg_config order by code",
                (rs, row) ->
                        new com.plant.eam.integration.api.IntegrationOperationsApi.State(
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getBoolean("enabled"),
                                rs.getString("status"),
                                rs.getInt("consecutive_failures"),
                                rs.getObject("last_success_at", OffsetDateTime.class),
                                rs.getObject("last_failure_at", OffsetDateTime.class)));
    }

    public List<IntegrationConfigView> list() {
        return jdbcTemplate.query(
                "select code, name, owner_module, enabled, mode, params::text as params, secrets_enc is not null as has_secrets, status, consecutive_failures, last_success_at, last_failure_at, last_test_at, last_test_result, version from sys.itg_config order by code",
                (rs, rowNum) ->
                        new IntegrationConfigView(
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("owner_module"),
                                rs.getBoolean("enabled"),
                                rs.getString("mode"),
                                readJson(rs.getString("params")),
                                rs.getBoolean("has_secrets"),
                                rs.getString("status"),
                                rs.getInt("consecutive_failures"),
                                rs.getObject("last_success_at", OffsetDateTime.class),
                                rs.getObject("last_failure_at", OffsetDateTime.class),
                                rs.getObject("last_test_at", OffsetDateTime.class),
                                rs.getString("last_test_result"),
                                rs.getInt("version")));
    }

    @Transactional
    public IntegrationConfigView update(
            String code, IntegrationConfigCommand command, UUID operatorId) {
        IntegrationDefinition definition = requireDefinition(code);
        if (operatorId == null) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        if (command.mode() != null
                && (definition.modes().isEmpty() || !definition.modes().contains(command.mode()))) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
        if (command.params() != null
                && (!command.params().isObject() || redactor.hasSecretKey(command.params()))) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
        String paramsJson = command.params() == null ? null : writeJson(command.params());
        String encryptedSecrets = null;
        if (command.secrets() != null) {
            if (!command.secrets().isObject()) {
                throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
            }
            encryptedSecrets = secretEnvelopeApi.encrypt(writeJson(command.secrets()));
        }
        int updated;
        if (command.secrets() == null) {
            updated =
                    jdbcTemplate.update(
                            "update sys.itg_config set enabled = ?, mode = ?, params = coalesce(?::jsonb, params), updated_at = ?, updated_by = ?, version = version + 1 where code = ? and version = ?",
                            command.enabled(),
                            command.mode(),
                            paramsJson,
                            OffsetDateTime.now(clock),
                            operatorId,
                            code,
                            command.version());
        } else {
            updated =
                    jdbcTemplate.update(
                            "update sys.itg_config set enabled = ?, mode = ?, params = coalesce(?::jsonb, params), secrets_enc = ?, updated_at = ?, updated_by = ?, version = version + 1 where code = ? and version = ?",
                            command.enabled(),
                            command.mode(),
                            paramsJson,
                            encryptedSecrets,
                            OffsetDateTime.now(clock),
                            operatorId,
                            code,
                            command.version());
        }
        if (updated != 1) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        "INTEGRATION_CONFIG_UPDATE",
                        "integration",
                        null,
                        null,
                        operatorId,
                        null,
                        "集成配置已更新",
                        new IntegrationConfigAuditDetail(
                                code,
                                command.enabled(),
                                command.mode(),
                                command.params() == null ? null : redactor.redact(command.params()),
                                command.secrets() != null)));
        return findView(code);
    }

    public IntegrationTestView test(String code) {
        requireDefinition(code);
        ConnectionTester tester = testers.get(code);
        if (tester == null) {
            throw new BizException(IntegrationErrors.CONNECTION_TESTER_UNAVAILABLE);
        }
        OffsetDateTime startedAt = OffsetDateTime.now(clock);
        IntegrationExecutionContext context = contextService.load(code);
        IntegrationConnectionResult result;
        boolean success;
        JsonNode summary;
        try {
            result = tester.test(context);
            success = result.success();
            summary = result.summary();
        } catch (Exception exception) {
            success = false;
            summary = objectMapper.createObjectNode().put("message", "连接测试失败");
        }
        OffsetDateTime finishedAt = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "update sys.itg_config set last_test_at = ?, last_test_result = ?, updated_at = ?, version = version + 1 where code = ?",
                finishedAt,
                success ? "连接测试成功" : "连接测试失败",
                finishedAt,
                code);
        if (success) {
            statusService.recordSuccess(code);
        } else {
            statusService.recordFailure(code);
        }
        logService.record(
                code,
                "OUT",
                "CONNECTION_TEST",
                null,
                null,
                redactor.redact(summary),
                null,
                Duration.between(startedAt, finishedAt),
                success,
                success ? null : "连接测试失败");
        return new IntegrationTestView(code, success, finishedAt, redactor.redact(summary));
    }

    IntegrationDefinition requireDefinition(String code) {
        IntegrationDefinition definition = catalog.find(code);
        if (definition == null) {
            throw new BizException(IntegrationErrors.CONFIGURATION_NOT_FOUND);
        }
        return definition;
    }

    private IntegrationConfigView findView(String code) {
        return jdbcTemplate.query(
                "select code, name, owner_module, enabled, mode, params::text as params, secrets_enc is not null as has_secrets, status, consecutive_failures, last_success_at, last_failure_at, last_test_at, last_test_result, version from sys.itg_config where code = ?",
                rs -> {
                    if (!rs.next()) {
                        throw new BizException(IntegrationErrors.CONFIGURATION_NOT_FOUND);
                    }
                    return new IntegrationConfigView(
                            rs.getString("code"),
                            rs.getString("name"),
                            rs.getString("owner_module"),
                            rs.getBoolean("enabled"),
                            rs.getString("mode"),
                            readJson(rs.getString("params")),
                            rs.getBoolean("has_secrets"),
                            rs.getString("status"),
                            rs.getInt("consecutive_failures"),
                            rs.getObject("last_success_at", OffsetDateTime.class),
                            rs.getObject("last_failure_at", OffsetDateTime.class),
                            rs.getObject("last_test_at", OffsetDateTime.class),
                            rs.getString("last_test_result"),
                            rs.getInt("version"));
                },
                code);
    }

    private JsonNode readJson(String value) {
        if (value == null) {
            return objectMapper.nullNode();
        }
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
    }

    private String writeJson(JsonNode value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
    }

    private record IntegrationConfigAuditDetail(
            String code, boolean enabled, String mode, JsonNode params, boolean secretsReset) {}
}
