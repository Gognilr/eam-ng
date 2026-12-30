package com.plant.eam.config.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.SwitchAccess;
import com.plant.eam.config.api.ConfigParameterView;
import com.plant.eam.config.api.FeatureFlagApi;
import com.plant.eam.config.api.FeatureFlagView;
import com.plant.eam.config.domain.ConfigErrors;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class ConfigManagementService implements FeatureFlagApi {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ConfigAuditWriter auditWriter;
    private final SwitchAccess switches;

    public ConfigManagementService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            ConfigAuditWriter auditWriter,
            SwitchAccess switches) {
        this.switches = switches;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.auditWriter = auditWriter;
    }

    @Transactional(readOnly = true)
    public List<ConfigParameterView> parameters() {
        return jdbcTemplate.query(
                "select id, code, module_code, name, value_type, value, default_value, min_value, max_value, description, editable, version from sys.cfg_param order by module_code, code",
                (rs, rowNum) ->
                        new ConfigParameterView(
                                rs.getString("code"),
                                rs.getString("module_code"),
                                rs.getString("name"),
                                rs.getString("value_type"),
                                rs.getString("value"),
                                rs.getString("default_value"),
                                rs.getString("min_value"),
                                rs.getString("max_value"),
                                rs.getString("description"),
                                rs.getBoolean("editable"),
                                rs.getLong("version")));
    }

    @Transactional
    public ConfigParameterView updateParameter(String code, String value, Long version) {
        if (version == null) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "缺少系统参数版本号");
        }
        if (code.startsWith("pm.predict.")) {
            switches.require(EDIT);
            lockVersion("pm.condition-forecast");
            if (enabled("pm.condition-forecast"))
                throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "请先关闭预测再调整参数");
        }
        ParameterState parameter = parameter(code);
        if (!parameter.editable()) {
            throw new BizException(ConfigErrors.BUILTIN_CONFIGURATION_IMMUTABLE, code);
        }
        validateValue(parameter, value);
        ConfigActor actor = ConfigActor.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.cfg_param set value = ?, updated_at = ?, updated_by = ?, version = version + 1 where code = ? and version = ?",
                        value,
                        OffsetDateTime.now(clock),
                        actor.id(),
                        code,
                        version);
        if (updated != 1) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, code);
        }
        auditWriter.write(
                "config.parameter.update",
                "CFG_PARAM",
                parameter.id(),
                "已修改系统参数",
                Map.of("code", code));
        return parameters().stream()
                .filter(view -> view.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, code));
    }

    @Transactional(readOnly = true)
    public List<FeatureFlagView> featureFlags() {
        return jdbcTemplate.query(
                "select code, module_code, name, enabled, description, version from sys.cfg_feature_flag order by module_code, code",
                (rs, rowNum) ->
                        new FeatureFlagView(
                                rs.getString("code"),
                                rs.getString("module_code"),
                                rs.getString("name"),
                                rs.getBoolean("enabled"),
                                rs.getString("description"),
                                rs.getLong("version")));
    }

    @Transactional
    public FeatureFlagView updateFeatureFlag(String code, boolean enabled, Long version) {
        if (version == null) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "缺少功能开关版本号");
        }
        if ("KB_QA".equalsIgnoreCase(code) || "knowledge.qa".equalsIgnoreCase(code))
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "知识问答暂缓");
        var manager = MANAGED.contains(code) ? switches.require(EDIT) : null;
        if (manager != null) {
            if (lockVersion(code) != version)
                throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, code);
            if (enabled) {
                String reason = blocked(code, version, true);
                if (reason != null && !reason.isBlank())
                    throw new BizException(ConfigErrors.CONFIGURATION_INVALID, reason);
            }
        }
        UUID id =
                jdbcTemplate
                        .query(
                                "select id from sys.cfg_feature_flag where code = ?",
                                (rs, rowNum) -> rs.getObject("id", UUID.class),
                                code)
                        .stream()
                        .findFirst()
                        .orElseThrow(
                                () -> new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, code));
        ConfigActor actor = ConfigActor.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.cfg_feature_flag set enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where code = ? and version = ?",
                        enabled,
                        OffsetDateTime.now(clock),
                        actor.id(),
                        code,
                        version);
        if (updated != 1) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, code);
        }
        auditWriter.write(
                "config.feature-flag.update",
                "CFG_FEATURE_FLAG",
                id,
                "已修改功能开关",
                Map.of("code", code, "enabled", enabled));
        if (manager != null) switches.recheck(manager, EDIT);
        return featureFlags().stream()
                .filter(flag -> flag.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, code));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean enabled(String code) {
        return jdbcTemplate
                .query(
                        "select enabled from sys.cfg_feature_flag where code = ?",
                        (rs, rowNum) -> rs.getBoolean("enabled"),
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ConfigErrors.REQUIRED_PARAMETER_MISSING, code));
    }

    private ParameterState parameter(String code) {
        return jdbcTemplate
                .query(
                        "select id, value_type, value, default_value, min_value, max_value, editable from sys.cfg_param where code = ?",
                        (rs, rowNum) ->
                                new ParameterState(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("value_type"),
                                        rs.getString("value"),
                                        rs.getString("default_value"),
                                        rs.getString("min_value"),
                                        rs.getString("max_value"),
                                        rs.getBoolean("editable")),
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, code));
    }

    private void validateValue(ParameterState parameter, String value) {
        if (value == null) {
            return;
        }
        try {
            switch (parameter.valueType()) {
                case "STRING" -> {}
                case "INTEGER", "DURATION_MIN" -> validateRange(new BigDecimal(value), parameter);
                case "DECIMAL" -> validateRange(new BigDecimal(value), parameter);
                case "BOOLEAN" -> {
                    if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                        throw new IllegalArgumentException();
                    }
                }
                case "JSON" -> objectMapper.readTree(value);
                default -> throw new IllegalArgumentException();
            }
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "系统参数值不符合类型或范围");
        }
    }

    private static void validateRange(BigDecimal value, ParameterState parameter) {
        if (parameter.minValue() != null
                && value.compareTo(new BigDecimal(parameter.minValue())) < 0) {
            throw new IllegalArgumentException();
        }
        if (parameter.maxValue() != null
                && value.compareTo(new BigDecimal(parameter.maxValue())) > 0) {
            throw new IllegalArgumentException();
        }
        if (("INTEGER".equals(parameter.valueType())
                        || "DURATION_MIN".equals(parameter.valueType()))
                && value.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException();
        }
    }

    private record ParameterState(
            UUID id,
            String valueType,
            String value,
            String defaultValue,
            String minValue,
            String maxValue,
            boolean editable) {}

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<
                    com.plant.eam.config.api.FlagRequirement>
            requirements;

    private static final String EDIT = "sys:config:edit";
    private static final java.util.Set<String> MANAGED =
            java.util.Set.of(
                    "inspection.missed-penalty",
                    "specialty.se-overdue-ban",
                    "pm.condition-forecast");

    @Override
    @Transactional
    public long lockVersion(String code) {
        return jdbcTemplate.queryForObject(
                "select version from sys.cfg_feature_flag where code=? for update",
                Long.class,
                code);
    }

    @Override
    @Transactional
    public boolean enabledForWrite(String code) {
        return jdbcTemplate
                .query(
                        "select enabled from sys.cfg_feature_flag where code=? for share",
                        (r, n) -> r.getBoolean(1),
                        code)
                .stream()
                .findFirst()
                .orElse(false);
    }

    private String blocked(String code, long version, boolean enabling) {
        if ("specialty.se-overdue-ban".equals(code)) return null;
        return requirements
                .orderedStream()
                .filter(r -> r.code().equals(code))
                .findFirst()
                .map(r -> java.util.Objects.toString(r.blocked(version, enabling), ""))
                .orElse("缺少启用依据");
    }

    @Transactional
    public List<com.plant.eam.config.api.SwitchOption> options() {
        var who = switches.require(EDIT);
        var options =
                featureFlags().stream()
                        .filter(f -> MANAGED.contains(f.code()))
                        .map(
                                f -> {
                                    var reason =
                                            f.enabled()
                                                    ? null
                                                    : blocked(f.code(), f.version(), false);
                                    var impact =
                                            switch (f.code()) {
                                                case "pm.condition-forecast" ->
                                                        "关闭后停止计算及办理，保留历史和巡检预警";
                                                case "inspection.missed-penalty" ->
                                                        "只影响后续考核，关闭后只统计";
                                                default -> "开启后仅对已核准适用且逾期的特种设备禁用，关闭后只提醒";
                                            };
                                    return new com.plant.eam.config.api.SwitchOption(
                                            f.code(),
                                            f.name(),
                                            f.enabled(),
                                            f.version(),
                                            f.description(),
                                            impact,
                                            reason,
                                            reason != null && !reason.isBlank()
                                                    ? List.of()
                                                    : List.of(f.enabled() ? "disable" : "enable"));
                                })
                        .toList();
        switches.recheck(who, EDIT);
        return options;
    }

    @Override
    @Transactional
    public long enabledVersion(String code) {
        return jdbcTemplate
                .query(
                        "select version from sys.cfg_feature_flag where code=? and enabled for share",
                        (r, n) -> r.getLong(1),
                        code)
                .stream()
                .findFirst()
                .orElse(-1L);
    }
}
