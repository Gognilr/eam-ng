package com.plant.eam.config.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.DictionaryItemView;
import com.plant.eam.config.api.NumberRuleView;
import com.plant.eam.config.api.NumberingApi;
import com.plant.eam.config.domain.ConfigErrors;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class NumberRuleService implements NumberingApi {

    private static final Set<String> DATE_FORMATS = Set.of("yyyy", "yyyyMM", "yyMMdd");
    private static final Set<String> RESET_PERIODS = Set.of("NONE", "YEAR", "MONTH", "DAY");
    private static final TypeReference<List<Map<String, Object>>> SEGMENTS_TYPE =
            new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Ids ids;
    private final DictionaryApi dictionaryApi;
    private final ConfigAuditWriter auditWriter;

    public NumberRuleService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            Ids ids,
            DictionaryApi dictionaryApi,
            ConfigAuditWriter auditWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.ids = ids;
        this.dictionaryApi = dictionaryApi;
        this.auditWriter = auditWriter;
    }

    @Transactional(readOnly = true)
    public List<NumberRuleView> rules() {
        return jdbcTemplate.query(
                "select code, name, segments::text, sample, enabled, version from sys.cfg_number_rule order by code",
                (rs, rowNum) ->
                        new NumberRuleView(
                                rs.getString("code"),
                                rs.getString("name"),
                                readSegments(rs.getString("segments")),
                                rs.getString("sample"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")));
    }

    @Transactional
    public NumberRuleView create(String code, String name, List<Map<String, Object>> segments) {
        validateRule(code, name, segments);
        if (exists(code)) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, code);
        }
        ConfigActor actor = ConfigActor.current();
        OffsetDateTime now = OffsetDateTime.now(clock);
        jdbcTemplate.update(
                "insert into sys.cfg_number_rule (id, created_at, created_by, updated_at, updated_by, version, code, name, segments, enabled) values (?, ?, ?, ?, ?, 0, ?, ?, ?::jsonb, true)",
                ids.newId(),
                now,
                actor.id(),
                now,
                actor.id(),
                code,
                name,
                writeJson(segments));
        auditWriter.write(
                "config.number-rule.create",
                "CFG_NUMBER_RULE",
                null,
                "已新增编码规则",
                Map.of("code", code));
        return find(code);
    }

    @Transactional
    public NumberRuleView update(
            String code,
            String name,
            List<Map<String, Object>> segments,
            boolean enabled,
            Long version) {
        if (version == null) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "缺少编码规则版本号");
        }
        validateRule(code, name, segments);
        ConfigActor actor = ConfigActor.current();
        int updated =
                jdbcTemplate.update(
                        "update sys.cfg_number_rule set name = ?, segments = ?::jsonb, enabled = ?, updated_at = ?, updated_by = ?, version = version + 1 where code = ? and version = ?",
                        name,
                        writeJson(segments),
                        enabled,
                        OffsetDateTime.now(clock),
                        actor.id(),
                        code,
                        version);
        if (updated != 1) {
            throw new BizException(ConfigErrors.CONFIGURATION_CONFLICT, code);
        }
        auditWriter.write(
                "config.number-rule.update",
                "CFG_NUMBER_RULE",
                null,
                "已修改编码规则",
                Map.of("code", code));
        return find(code);
    }

    @Transactional(readOnly = true)
    public String previewRule(String code, Map<String, Object> context) {
        List<Map<String, Object>> segments = rule(code).segments();
        return render(code, segments, context == null ? Map.of() : context, false);
    }

    @Override
    @Transactional
    public String next(String ruleCode, Map<String, Object> context) {
        RuleState rule = rule(ruleCode);
        if (!rule.enabled()) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码规则已停用：" + ruleCode);
        }
        return render(ruleCode, rule.segments(), context == null ? Map.of() : context, true);
    }

    @Override
    @Transactional(readOnly = true)
    public String preview(String ruleCode, Map<String, Object> context) {
        RuleState rule = rule(ruleCode);
        return render(ruleCode, rule.segments(), context == null ? Map.of() : context, false);
    }

    private String render(
            String ruleCode,
            List<Map<String, Object>> segments,
            Map<String, Object> context,
            boolean allocate) {
        StringBuilder result = new StringBuilder();
        StringBuilder scope = new StringBuilder();
        LocalDate today = LocalDate.now(clock);
        for (Map<String, Object> segment : segments) {
            String type = text(segment, "type");
            switch (type) {
                case "TEXT" -> appendSegment(result, scope, text(segment, "value"));
                case "DATE" ->
                        appendSegment(
                                result,
                                scope,
                                today.format(
                                        DateTimeFormatter.ofPattern(
                                                text(segment, "format"), Locale.ROOT)));
                case "FIELD" -> appendSegment(result, scope, resolveField(segment, context));
                case "ORG" -> appendSegment(result, scope, contextValue(segment, context));
                case "SEQ" -> {
                    String reset = text(segment, "reset");
                    String scopeKey = scope.toString();
                    if (!"NONE".equals(reset)) {
                        scopeKey += "#" + resetKey(reset, today);
                    }
                    if (scopeKey.isEmpty()) {
                        scopeKey = "GLOBAL";
                    }
                    // hardcode-ok: P3 sys.cfg_number_seq.scope_key varchar(100) storage limit.
                    if (scopeKey.length() > 100) {
                        throw new BizException(
                                ConfigErrors.CONFIGURATION_INVALID, "编码规则重置键超过 100 个字符");
                    }
                    long sequence =
                            allocate
                                    ? allocateSequence(ruleCode, scopeKey)
                                    : peekSequence(ruleCode, scopeKey);
                    String digits =
                            String.format(
                                    Locale.ROOT, "%0" + integer(segment, "width") + "d", sequence);
                    result.append(digits);
                }
                default ->
                        throw new BizException(
                                ConfigErrors.CONFIGURATION_INVALID, "未知编码段类型：" + type);
            }
        }
        // hardcode-ok: P3 sys.cfg_number_rule.sample varchar(60) preview limit.
        if (result.length() > 60) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "生成的编号超过 60 个字符");
        }
        return result.toString();
    }

    private long allocateSequence(String code, String scopeKey) {
        return jdbcTemplate.queryForObject(
                "insert into sys.cfg_number_seq (rule_code, scope_key, current_value, updated_at) values (?, ?, 1, ?) on conflict (rule_code, scope_key) do update set current_value = sys.cfg_number_seq.current_value + 1, updated_at = excluded.updated_at returning current_value",
                Long.class,
                code,
                scopeKey,
                OffsetDateTime.now(clock));
    }

    private long peekSequence(String code, String scopeKey) {
        return jdbcTemplate
                .query(
                        "select current_value from sys.cfg_number_seq where rule_code = ? and scope_key = ?",
                        (rs, rowNum) -> rs.getLong("current_value"),
                        code,
                        scopeKey)
                .stream()
                .findFirst()
                .map(value -> value + 1)
                .orElse(1L);
    }

    private String resolveField(Map<String, Object> segment, Map<String, Object> context) {
        String key = text(segment, "key");
        Object rawValue = context.get(key);
        if (rawValue == null) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "取号上下文缺少字段：" + key);
        }
        Object dictValue = segment.get("dictType");
        if (dictValue instanceof String dictType && !dictType.isBlank()) {
            DictionaryItemView item =
                    dictionaryApi.item(dictType, String.valueOf(rawValue)).orElse(null);
            if (item != null && item.extra().get("shortCode") instanceof String shortCode) {
                return shortCode;
            }
        }
        return String.valueOf(rawValue);
    }

    private static String contextValue(Map<String, Object> segment, Map<String, Object> context) {
        String key = text(segment, "key");
        Object value = context.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "取号上下文缺少组织简码：" + key);
        }
        return String.valueOf(value);
    }

    private static void appendSegment(StringBuilder output, StringBuilder scope, String value) {
        output.append(value);
        scope.append(value);
    }

    private static String resetKey(String period, LocalDate today) {
        return switch (period) {
            case "YEAR" -> today.format(DateTimeFormatter.ofPattern("yyyy", Locale.ROOT));
            case "MONTH" -> today.format(DateTimeFormatter.ofPattern("yyyyMM", Locale.ROOT));
            case "DAY" -> today.format(DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT));
            case "NONE" -> "";
            default -> throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "流水重置周期无效");
        };
    }

    private RuleState rule(String code) {
        return jdbcTemplate
                .query(
                        "select code, name, segments::text, enabled from sys.cfg_number_rule where code = ?",
                        (rs, rowNum) ->
                                new RuleState(
                                        rs.getString("code"),
                                        rs.getString("name"),
                                        readSegments(rs.getString("segments")),
                                        rs.getBoolean("enabled")),
                        code)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ConfigErrors.CONFIGURATION_NOT_FOUND, code));
    }

    private NumberRuleView find(String code) {
        return jdbcTemplate.queryForObject(
                "select code, name, segments::text, sample, enabled, version from sys.cfg_number_rule where code = ?",
                (rs, rowNum) ->
                        new NumberRuleView(
                                rs.getString("code"),
                                rs.getString("name"),
                                readSegments(rs.getString("segments")),
                                rs.getString("sample"),
                                rs.getBoolean("enabled"),
                                rs.getLong("version")),
                code);
    }

    private boolean exists(String code) {
        Integer count =
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.cfg_number_rule where code = ?",
                        Integer.class,
                        code);
        return count != null && count > 0;
    }

    private List<Map<String, Object>> readSegments(String json) {
        try {
            return objectMapper.readValue(json, SEGMENTS_TYPE);
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码段 JSON 无效");
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码规则 JSON 无效");
        }
    }

    private static void validateRule(String code, String name, List<Map<String, Object>> segments) {
        if (code == null || !code.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码规则编码格式无效");
        }
        // hardcode-ok: P3 sys.cfg_number_rule.name varchar(100) storage limit.
        if (name == null || name.isBlank() || name.length() > 100) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码规则名称无效");
        }
        if (segments == null || segments.isEmpty()) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码规则至少需要一个编码段");
        }
        int sequences = 0;
        int dateSegments = 0;
        for (Map<String, Object> segment : segments) {
            String type = text(segment, "type");
            switch (type) {
                case "TEXT" -> requireText(segment, "value");
                case "DATE" -> {
                    dateSegments++;
                    if (!DATE_FORMATS.contains(text(segment, "format"))) {
                        throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "日期格式无效");
                    }
                }
                case "FIELD", "ORG" -> requireText(segment, "key");
                case "SEQ" -> {
                    sequences++;
                    int width = integer(segment, "width");
                    if (width < 1
                            || width > 19 // hardcode-ok: Java long represents at most 19 decimal
                            // digits.
                            || !RESET_PERIODS.contains(text(segment, "reset"))) {
                        throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "流水号位数或重置周期无效");
                    }
                }
                default ->
                        throw new BizException(
                                ConfigErrors.CONFIGURATION_INVALID, "未知编码段类型：" + type);
            }
        }
        if (sequences > 1) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码规则最多只能包含一个流水号段");
        }
        if (sequences == 0 && dateSegments == 0) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "不含流水号段的编码规则必须包含日期段");
        }
    }

    private static void requireText(Map<String, Object> segment, String key) {
        String value = text(segment, key);
        if (value == null || value.isBlank()) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码段缺少字段：" + key);
        }
    }

    private static String text(Map<String, Object> segment, String key) {
        Object value = segment.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Map<String, Object> segment, String key) {
        Object value = segment.get(key);
        try {
            return value instanceof Number number
                    ? number.intValue()
                    : Integer.parseInt(String.valueOf(value));
        } catch (RuntimeException exception) {
            throw new BizException(ConfigErrors.CONFIGURATION_INVALID, "编码段数值无效：" + key);
        }
    }

    private record RuleState(
            String code, String name, List<Map<String, Object>> segments, boolean enabled) {}
}
