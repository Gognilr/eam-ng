package com.plant.eam.feature.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.api.ModuleStatusApi;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.security.SwitchAccess;
import com.plant.eam.feature.api.ModuleImpactItem;
import com.plant.eam.feature.api.ModuleImpactView;
import com.plant.eam.feature.api.ModuleStateView;
import com.plant.eam.feature.api.ModuleToggleCommand;
import com.plant.eam.feature.api.ModuleToggleLogView;
import com.plant.eam.feature.api.ModuleToggled;
import com.plant.eam.feature.domain.FeatureErrors;
import com.plant.eam.feature.spi.ModuleToggleImpactProvider;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class FeatureManagementService
        implements ModuleStatusApi,
                com.plant.eam.feature.api.FeatureGuardApi,
                com.plant.eam.feature.api.FeatureOperationsApi {

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final ObjectMapper objectMapper;
    private final AuditApi auditApi;
    private final ApplicationEventPublisher eventPublisher;
    private final List<EamModule> modules;
    private final List<ModuleToggleImpactProvider> impactProviders;
    private final SwitchAccess switches;

    public FeatureManagementService(
            JdbcTemplate jdbcTemplate,
            Ids ids,
            Clock clock,
            ObjectMapper objectMapper,
            AuditApi auditApi,
            ApplicationEventPublisher eventPublisher,
            List<EamModule> modules,
            List<ModuleToggleImpactProvider> impactProviders,
            SwitchAccess switches) {
        this.switches = switches;
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.objectMapper = objectMapper;
        this.auditApi = auditApi;
        this.eventPublisher = eventPublisher;
        this.modules = modules;
        this.impactProviders = impactProviders;
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.plant.eam.feature.api.FeatureOperationsApi.State> operationalStates() {
        return list().stream()
                .map(
                        m ->
                                new com.plant.eam.feature.api.FeatureOperationsApi.State(
                                        m.code(), m.name(), m.toggleable(), m.enabled()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ModuleStateView> list() {
        return jdbcTemplate.query(
                "select code, name, parent_code, toggleable, enabled, degradation_note, changed_at, changed_by, version from sys.mod_module order by parent_code nulls first, code",
                (rs, rowNum) ->
                        new ModuleStateView(
                                rs.getString("code"),
                                rs.getString("name"),
                                rs.getString("parent_code"),
                                rs.getBoolean("toggleable"),
                                rs.getBoolean("enabled"),
                                rs.getString("degradation_note"),
                                rs.getObject("changed_at", OffsetDateTime.class),
                                rs.getObject("changed_by", UUID.class),
                                rs.getInt("version")));
    }

    @Transactional(readOnly = true)
    public ModuleImpactView impact(String moduleCode) {
        requireModule(moduleCode);
        List<ModuleImpactItem> items = new ArrayList<>();
        for (EamModule module : modules) {
            if (module.dependsOn().contains(moduleCode) && isEnabled(module.code())) {
                items.add(
                        new ModuleImpactItem(
                                "DEPENDENT_MODULE", "启用中的模块依赖“" + module.name() + "”", 1));
            }
        }
        for (ModuleToggleImpactProvider provider : impactProviders) {
            if (provider.moduleCode().equals(moduleCode)) {
                items.addAll(provider.impacts());
            }
        }
        return new ModuleImpactView(moduleCode, items);
    }

    @Transactional
    public ModuleStateView toggle(
            String moduleCode, boolean enabled, ModuleToggleCommand command, UUID operatorId) {
        if (MANAGED.contains(moduleCode)) {
            switches.recheck(operatorId, TOGGLE);
            jdbcTemplate.queryForList(
                    "select code from sys.mod_module where code=? for update", moduleCode);
        }
        ModuleStateView current = requireModule(moduleCode);
        if (!current.toggleable()) {
            throw new BizException(FeatureErrors.MODULE_NOT_TOGGLEABLE);
        }
        if (operatorId == null) {
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        }
        if (command == null || command.version() == null || command.reason() == null) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        String reason = command.reason().strip();
        if (reason.isEmpty()) {
            throw new BizException(CommonErrors.VALIDATION_FAILED);
        }
        if (current.version() != command.version()) {
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        if (current.enabled() == enabled) {
            return current;
        }

        if (MANAGED.contains(moduleCode)) {
            var reasonBlocked = blocker(current, operatorId);
            if (reasonBlocked != null)
                throw new BizException(CommonErrors.VERSION_CONFLICT, reasonBlocked);
        }
        ModuleImpactView impact = impact(moduleCode);
        OffsetDateTime now = OffsetDateTime.now(clock);
        int updated =
                jdbcTemplate.update(
                        "update sys.mod_module set enabled = ?, changed_at = ?, changed_by = ?, updated_at = ?, updated_by = ?, version = version + 1 where code = ? and toggleable = true and version = ?",
                        enabled,
                        now,
                        operatorId,
                        now,
                        operatorId,
                        moduleCode,
                        command.version());
        if (updated != 1) {
            throw new BizException(FeatureErrors.MODULE_STATE_CONFLICT);
        }
        insertLog(moduleCode, enabled ? "ENABLE" : "DISABLE", reason, impact, operatorId, now);
        var auditId =
                auditApi.log(
                        new AuditCommand(
                                "CONFIG",
                                enabled ? "MODULE_ENABLE" : "MODULE_DISABLE",
                                "feature",
                                null,
                                null,
                                operatorId,
                                null,
                                enabled ? "模块已启用" : "模块已停用",
                                new ModuleToggleAuditDetail(moduleCode, reason, impact.items())));
        if (auditId == null) throw new BizException(CommonErrors.VERSION_CONFLICT);
        eventPublisher.publishEvent(new ModuleToggled(moduleCode, enabled, operatorId, now));
        if (MANAGED.contains(moduleCode)) {
            switches.recheck(operatorId, TOGGLE);
            // 复核本次动作原版依据，含提交前过期、撤回和停用联动失败。
            if (blocker(current, operatorId) != null)
                throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        return requireModule(moduleCode);
    }

    @Transactional(readOnly = true)
    public List<ModuleToggleLogView> logs(String moduleCode) {
        requireModule(moduleCode);
        return jdbcTemplate.query(
                "select id, module_code, action, reason, impact::text as impact, operator_id, occurred_at from sys.mod_toggle_log where module_code = ? order by occurred_at desc, id desc",
                (rs, rowNum) ->
                        new ModuleToggleLogView(
                                rs.getObject("id", UUID.class),
                                rs.getString("module_code"),
                                rs.getString("action"),
                                rs.getString("reason"),
                                parseJson(rs.getString("impact")),
                                rs.getObject("operator_id", UUID.class),
                                rs.getObject("occurred_at", OffsetDateTime.class)),
                moduleCode);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isEnabled(String moduleCode) {
        return Boolean.TRUE.equals(
                jdbcTemplate.query(
                        "select module.enabled and coalesce(parent.enabled, true) from sys.mod_module module left join sys.mod_module parent on parent.code = module.parent_code where module.code = ?",
                        rs -> rs.next() ? rs.getBoolean(1) : null,
                        moduleCode));
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean enabledForWrite(String code) {
        return jdbcTemplate.query(
                        "select enabled from sys.mod_module where code=? for share",
                        rs -> rs.next() && rs.getBoolean(1),
                        code)
                && isEnabled(code);
    }

    private ModuleStateView requireModule(String moduleCode) {
        ModuleStateView module =
                jdbcTemplate.query(
                        "select code, name, parent_code, toggleable, enabled, degradation_note, changed_at, changed_by, version from sys.mod_module where code = ?",
                        rs ->
                                rs.next()
                                        ? new ModuleStateView(
                                                rs.getString("code"),
                                                rs.getString("name"),
                                                rs.getString("parent_code"),
                                                rs.getBoolean("toggleable"),
                                                rs.getBoolean("enabled"),
                                                rs.getString("degradation_note"),
                                                rs.getObject("changed_at", OffsetDateTime.class),
                                                rs.getObject("changed_by", UUID.class),
                                                rs.getInt("version"))
                                        : null,
                        moduleCode);
        if (module == null) {
            throw new BizException(CommonErrors.NOT_FOUND);
        }
        return module;
    }

    private void insertLog(
            String moduleCode,
            String action,
            String reason,
            ModuleImpactView impact,
            UUID operatorId,
            OffsetDateTime occurredAt) {
        try {
            jdbcTemplate.update(
                    "insert into sys.mod_toggle_log (id, module_code, action, reason, impact, operator_id, occurred_at) values (?, ?, ?, ?, ?::jsonb, ?, ?)",
                    ids.newId(),
                    moduleCode,
                    action,
                    reason,
                    objectMapper.writeValueAsString(impact),
                    operatorId,
                    occurredAt);
        } catch (JacksonException exception) {
            throw new IllegalStateException("模块影响清单无法序列化", exception);
        }
    }

    private JsonNode parseJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (JacksonException exception) {
            throw new IllegalStateException("模块启停记录格式无效", exception);
        }
    }

    private record ModuleToggleAuditDetail(
            String moduleCode, String reason, List<ModuleImpactItem> impact) {}

    private static final String TOGGLE = "ops:module:toggle";
    private static final java.util.Set<String> MANAGED =
            java.util.Set.of("permit", "submission", "hazard.risk", "hazard.act");

    public record ModuleOption(
            String code,
            String name,
            boolean enabled,
            int version,
            String condition,
            String impact,
            String blocked,
            List<String> availableActions) {}

    private String blocker(ModuleStateView row, UUID actor) {
        if (!row.toggleable()) return "模块不允许切换";
        if (row.parentCode() != null && !isEnabled(row.parentCode())) return "所属模块未启用";
        var providers =
                impactProviders.stream().filter(p -> row.code().equals(p.moduleCode())).toList();
        if (providers.size() != 1) return "缺少唯一的模块启停核实服务";
        return providers.getFirst().blocker(!row.enabled(), row.version(), actor);
    }

    @Transactional
    public List<ModuleOption> options() {
        UUID actor = switches.require(TOGGLE);
        var options =
                list().stream()
                        .filter(r -> MANAGED.contains(r.code()))
                        .map(
                                row -> {
                                    var reason = blocker(row, actor);
                                    String detail =
                                            impact(row.code()).items().stream()
                                                    .map(
                                                            i ->
                                                                    i.description()
                                                                            + (i.count() > 0
                                                                                    ? "（"
                                                                                            + i
                                                                                                    .count()
                                                                                            + "）"
                                                                                    : ""))
                                                    .collect(
                                                            java.util.stream.Collectors.joining(
                                                                    "，"));
                                    return new ModuleOption(
                                            row.code(),
                                            row.name(),
                                            row.enabled(),
                                            row.version(),
                                            switch (row.code()) {
                                                case "permit" -> "须有启用批准，复核和演练有效。在办、隔离及恢复逐票核实";
                                                case "submission" -> "启用的模拟通道、有效映射和维护授权，真实报送未开放";
                                                default -> row.degradationNote();
                                            },
                                            detail,
                                            reason,
                                            reason == null
                                                    ? List.of(row.enabled() ? "disable" : "enable")
                                                    : List.of());
                                })
                        .toList();
        switches.recheck(actor, TOGGLE);
        return options;
    }
}
