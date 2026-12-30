package com.plant.eam.integration.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.SecretEnvelopeApi;
import com.plant.eam.common.security.SwitchAccess;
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
        implements com.plant.eam.integration.api.IntegrationOperationsApi,
                com.plant.eam.integration.api.IntegrationModeApi {
    public Mode mode(String code) {
        return jdbcTemplate
                .query(
                        "select enabled,mode,status from sys.itg_config where code=?",
                        (r, n) -> new Mode(r.getBoolean(1), r.getString(2), r.getString(3)),
                        code)
                .stream()
                .findFirst()
                .orElse(new Mode(false, "NONE", "DISABLED"));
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
    private final SwitchAccess switches;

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
            List<ConnectionTester> connectionTesters,
            SwitchAccess switches) {
        this.switches = switches;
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
        var auditId =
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
                                        command.params() == null
                                                ? null
                                                : redactor.redact(command.params()),
                                        command.secrets() != null)));
        if (auditId == null) throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (command.params() != null || command.secrets() != null || !command.enabled()) {
            jdbcTemplate.update(
                    "update sys.itg_config set last_test_at=null,last_test_result=null where code=?",
                    code);
        }
        return findView(code);
    }

    @Transactional
    public IntegrationTestView test(String code) {
        var tested = findView(code);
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
        int saved =
                jdbcTemplate.update(
                        "update sys.itg_config set last_test_at = ?, last_test_result = ?, updated_at = ?, version = version + 1 where code = ? and version = ?",
                        finishedAt,
                        success ? "连接测试成功" : "连接测试失败",
                        finishedAt,
                        code,
                        tested.version());
        if (saved != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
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

    private static final String EDIT = "ops:integration:edit";

    public record IntegrationOption(
            String code,
            String name,
            boolean enabled,
            int version,
            String mode,
            String status,
            String condition,
            String impact,
            String blocked,
            List<String> availableActions) {}

    private IntegrationOption option(IntegrationConfigView v) {
        String condition =
                switch (v.code()) {
                    case "U8" -> "须配置并验证只读视图连接";
                    case "ACCESS_CONTROL" -> "须已配置文件交换或 ICC 接口并验证";
                    case "VIDEO" -> "须已配置视频平台、区域摄像头并验证";
                    case "DINGTALK" -> "须已配置通知通道并验证";
                    default -> throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
                };
        String impact =
                switch (v.code()) {
                    case "U8" -> "仅从 U8 读取，关闭后暂停同步";
                    case "ACCESS_CONTROL" -> "使用当前门禁档位，关闭后不再联动";
                    case "VIDEO" -> "只对有权人员提供区域视频联动";
                    default -> "只发无业务内容的提醒，关闭后保留站内消息";
                };
        String blocked = null;
        if (!v.enabled()) {
            if ("ACCESS_CONTROL".equals(v.code())
                    && !"FILE".equals(v.mode())
                    && !"ICC_API".equals(v.mode())) blocked = "尚未选用接入档位";
            else if (!testers.containsKey(v.code())) blocked = "本机缺少该通道的连接验证服务";
            else if (v.lastTestAt() == null
                    || !"连接测试成功".equals(v.lastTestResult())
                    || !"OK".equals(v.status())) blocked = "当前配置尚无有效的成功连接验证";
        }
        return new IntegrationOption(
                v.code(),
                v.name(),
                v.enabled(),
                v.version(),
                v.mode(),
                v.status(),
                condition,
                impact,
                blocked,
                blocked == null ? List.of(v.enabled() ? "disable" : "enable") : List.of());
    }

    public List<IntegrationOption> options() {
        var actor = switches.require(EDIT);
        var options =
                list().stream()
                        .filter(v -> catalog.find(v.code()) != null)
                        .map(this::option)
                        .toList();
        switches.recheck(actor, EDIT);
        return options;
    }

    @Transactional
    public IntegrationOption switchState(String code, boolean enabled, int version) {
        var actor = switches.require(EDIT);
        var before = findView(code);
        if (before.version() != version || before.enabled() == enabled)
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        return option(
                save(
                        code,
                        new IntegrationConfigCommand(enabled, before.mode(), null, null, version),
                        actor));
    }

    @Transactional
    public IntegrationConfigView save(String code, IntegrationConfigCommand command, UUID actor) {
        switches.recheck(actor, EDIT);
        var current = findView(code);
        if (command.version() == null || current.version() != command.version())
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        boolean changed =
                command.params() != null
                        || command.secrets() != null
                        || !java.util.Objects.equals(command.mode(), current.mode());
        if (command.enabled()
                && (changed || !current.enabled() && option(current).blocked() != null))
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        var result = update(code, command, actor);
        switches.recheck(actor, EDIT);
        return result;
    }
}
