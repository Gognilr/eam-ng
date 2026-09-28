package com.plant.eam.rule.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.RuleHitPolicy;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.config.spi.ConfigApplyMode;
import com.plant.eam.config.spi.ConfigChangeType;
import com.plant.eam.config.spi.ConfigContributor;
import com.plant.eam.config.spi.ConfigDiffEntry;
import com.plant.eam.config.spi.ConfigDiffResult;
import com.plant.eam.config.spi.ConfigItem;
import com.plant.eam.config.spi.ConfigPackageInvalidException;
import com.plant.eam.config.spi.ExportScope;
import com.plant.eam.rule.domain.RuleRowDefinition;
import com.plant.eam.rule.domain.RuleSetValidator;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
class RuleConfigContributor implements ConfigContributor {

    private static final Set<String> HIT_POLICIES = Set.of("FIRST", "MERGE", "COLLECT");
    private static final TypeReference<Map<String, Object>> JSON_OBJECT = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final Map<String, ModuleRuleSetTypeDef> types;
    private final RuleSetValidator ruleSetValidator = new RuleSetValidator();

    RuleConfigContributor(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            List<EamModule> modules) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
        Map<String, ModuleRuleSetTypeDef> registered = new TreeMap<>();
        for (EamModule module : modules) {
            for (ModuleRuleSetTypeDef type : module.ruleSetTypes()) {
                if (registered.putIfAbsent(type.code(), type) != null) {
                    throw new IllegalStateException("规则集类型编码重复：" + type.code());
                }
            }
        }
        this.types = Map.copyOf(registered);
    }

    @Override
    public String section() {
        return "rule";
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConfigItem> export(ExportScope scope) {
        List<String> codes =
                jdbcTemplate.query(
                        "select type_code from sys.rule_set order by type_code",
                        (rs, rowNum) -> rs.getString("type_code"));
        List<ConfigItem> result = new ArrayList<>();
        for (String code : codes) {
            if (!types.containsKey(code) || !scope.includes(code)) {
                continue;
            }
            RuleSetState state = state(code);
            if (state != null) {
                result.add(new ConfigItem(code, state.name(), state.content(), null));
            }
        }
        return List.copyOf(result);
    }

    @Override
    @Transactional(readOnly = true)
    public ConfigDiffResult diff(List<ConfigItem> incoming) {
        List<ConfigDiffEntry> entries =
                incoming.stream()
                        .map(
                                item -> {
                                    requireRegisteredType(item.code());
                                    RuleSetState current = state(item.code());
                                    ConfigChangeType change =
                                            current == null
                                                    ? ConfigChangeType.NEW
                                                    : same(current, item)
                                                            ? ConfigChangeType.SAME
                                                            : ConfigChangeType.MODIFIED;
                                    return new ConfigDiffEntry(item.code(), item.name(), change);
                                })
                        .toList();
        return new ConfigDiffResult(section(), entries);
    }

    @Override
    @Transactional
    public void apply(List<ConfigItem> items, ConfigApplyMode mode) {
        if (mode != ConfigApplyMode.ADD_AND_UPDATE) {
            throw invalid("不支持的规则集配置应用模式");
        }
        for (ConfigItem item : items) {
            ModuleRuleSetTypeDef type = requireRegisteredType(item.code());
            RuleDefinition definition = validate(item, type);
            ExistingRuleSet existing = lockRuleSet(item.code());
            OffsetDateTime now = OffsetDateTime.now(clock);
            UUID ruleSetId;
            int versionNo;
            if (existing == null) {
                ruleSetId = ids.newId();
                versionNo = 1;
                jdbcTemplate.update(
                        "insert into sys.rule_set (id, created_at, created_by, updated_at, updated_by, version, type_code, name, description) values (?, ?, ?, ?, ?, 0, ?, ?, ?)",
                        ruleSetId,
                        now,
                        actorId(),
                        now,
                        actorId(),
                        item.code(),
                        item.name(),
                        definition.description());
            } else {
                ruleSetId = existing.id();
                versionNo =
                        jdbcTemplate.queryForObject(
                                "select coalesce(max(version_no), 0) + 1 from sys.rule_set_version where rule_set_id = ?",
                                Integer.class,
                                ruleSetId);
                jdbcTemplate.update(
                        "update sys.rule_set set name = ?, description = ?, updated_at = ?, updated_by = ?, version = version + 1 where id = ?",
                        item.name(),
                        definition.description(),
                        now,
                        actorId(),
                        ruleSetId);
            }
            UUID versionId = ids.newId();
            jdbcTemplate.update(
                    "insert into sys.rule_set_version (id, created_at, created_by, updated_at, updated_by, version, rule_set_id, version_no, status, hit_policy, change_note) values (?, ?, ?, ?, ?, 0, ?, ?, 'DRAFT', ?, ?)",
                    versionId,
                    now,
                    actorId(),
                    now,
                    actorId(),
                    ruleSetId,
                    versionNo,
                    definition.hitPolicy(),
                    "配置包导入草稿");
            for (RuleRow row : definition.rows()) {
                jdbcTemplate.update(
                        "insert into sys.rule_row (id, created_at, created_by, updated_at, updated_by, version, version_id, seq, name, condition, outputs, enabled, remark) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)",
                        ids.newId(),
                        now,
                        actorId(),
                        now,
                        actorId(),
                        versionId,
                        row.sequence(),
                        row.name(),
                        writeJson(row.condition()),
                        writeJson(row.outputs()),
                        row.enabled(),
                        row.remark());
            }
        }
    }

    private RuleSetState state(String code) {
        List<RuleSetHeader> headers =
                jdbcTemplate.query(
                        "select id, type_code, name, description, current_version_id from sys.rule_set where type_code = ?",
                        (rs, rowNum) ->
                                new RuleSetHeader(
                                        rs.getObject("id", UUID.class),
                                        rs.getString("type_code"),
                                        rs.getString("name"),
                                        rs.getString("description"),
                                        rs.getObject("current_version_id", UUID.class)),
                        code);
        if (headers.isEmpty()) {
            return null;
        }
        RuleSetHeader header = headers.getFirst();
        List<VersionHeader> versions =
                jdbcTemplate.query(
                        "select id, hit_policy from sys.rule_set_version where rule_set_id = ? order by case when id = ? then 0 else 1 end, version_no desc limit 1",
                        (rs, rowNum) ->
                                new VersionHeader(
                                        rs.getObject("id", UUID.class), rs.getString("hit_policy")),
                        header.id(),
                        header.currentVersionId());
        if (versions.isEmpty()) {
            return new RuleSetState(header.name(), header.description(), Map.of("rows", List.of()));
        }
        VersionHeader version = versions.getFirst();
        List<Map<String, Object>> rows =
                jdbcTemplate.query(
                        "select seq, name, condition::text, outputs::text, enabled, remark from sys.rule_row where version_id = ? order by seq",
                        (rs, rowNum) -> {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("seq", rs.getInt("seq"));
                            row.put("name", rs.getString("name"));
                            row.put("condition", readObject(rs.getString("condition")));
                            row.put("outputs", readObject(rs.getString("outputs")));
                            row.put("enabled", rs.getBoolean("enabled"));
                            row.put("remark", rs.getString("remark"));
                            return row;
                        },
                        version.id());
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("hitPolicy", version.hitPolicy());
        content.put("description", header.description());
        content.put("rows", rows);
        return new RuleSetState(header.name(), header.description(), content);
    }

    private ExistingRuleSet lockRuleSet(String code) {
        return jdbcTemplate
                .query(
                        "select id from sys.rule_set where type_code = ? for update",
                        (rs, rowNum) -> new ExistingRuleSet(rs.getObject("id", UUID.class)),
                        code)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private ModuleRuleSetTypeDef requireRegisteredType(String code) {
        ModuleRuleSetTypeDef type = types.get(code);
        if (type == null) {
            throw invalid("规则集类型未由模块声明：" + code);
        }
        return type;
    }

    private RuleDefinition validate(ConfigItem item, ModuleRuleSetTypeDef type) {
        // hardcode-ok: P2 sys.rule_set.name varchar(100) storage limit.
        if (item.name() == null || item.name().isBlank() || item.name().length() > 100) {
            throw invalid("规则集名称无效：" + item.code());
        }
        try {
            RuleContent content =
                    objectMapper.readValue(
                            objectMapper.writeValueAsBytes(item.content()), RuleContent.class);
            if (!HIT_POLICIES.contains(content.hitPolicy())) {
                throw invalid("规则集命中策略无效：" + item.code());
            }
            RuleHitPolicy policy = RuleHitPolicy.valueOf(content.hitPolicy());
            if (!type.allowedHitPolicies().contains(policy)) {
                throw invalid("模块未允许该规则集命中策略：" + item.code());
            }
            if (content.rows() == null || content.rows().isEmpty()) {
                throw invalid("规则集缺少规则行：" + item.code());
            }
            List<RuleRowDefinition> definitions = new ArrayList<>();
            List<RuleRow> rows = new ArrayList<>();
            int priorSequence = 0;
            for (RuleRowContent row : content.rows()) {
                if (row.sequence() == null
                        || row.sequence() <= priorSequence
                        || row.condition() == null
                        || row.outputs() == null) {
                    throw invalid("规则行序号、条件或输出无效：" + item.code());
                }
                // hardcode-ok: P2 sys.rule_row.name varchar(100) storage limit.
                if (row.name() != null && row.name().length() > 100) {
                    throw invalid("规则行名称不能超过 100 个字符");
                }
                // hardcode-ok: P2 sys.rule_row.remark varchar(300) storage limit.
                if (row.remark() != null && row.remark().length() > 300) {
                    throw invalid("规则行备注不能超过 300 个字符");
                }
                priorSequence = row.sequence();
                definitions.add(
                        new RuleRowDefinition(
                                ids.newId(), row.sequence(), row.condition(), row.outputs()));
                rows.add(
                        new RuleRow(
                                row.sequence(),
                                row.name(),
                                row.condition(),
                                row.outputs(),
                                row.enabled() == null || row.enabled(),
                                row.remark()));
            }
            List<String> requiredOutputs =
                    type.outputs().stream()
                            .filter(ModuleRuleOutputDef::required)
                            .map(ModuleRuleOutputDef::key)
                            .toList();
            ruleSetValidator.requireFallback(definitions, requiredOutputs);
            return new RuleDefinition(policy.name(), content.description(), List.copyOf(rows));
        } catch (BizException exception) {
            throw exception;
        } catch (Exception exception) {
            throw invalid("规则集配置内容格式无效：" + item.code());
        }
    }

    private boolean same(RuleSetState current, ConfigItem incoming) {
        return java.util.Objects.equals(current.name(), incoming.name())
                && objectMapper
                        .valueToTree(current.content())
                        .equals(objectMapper.valueToTree(incoming.content()));
    }

    private Map<String, Object> readObject(String value) {
        try {
            return objectMapper.readValue(value, JSON_OBJECT);
        } catch (Exception exception) {
            throw invalid("规则行 JSON 无效");
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw invalid("规则行 JSON 无法序列化");
        }
    }

    private UUID actorId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UserPrincipal user
                ? user.userId()
                : null;
    }

    private static ConfigPackageInvalidException invalid(String detail) {
        return new ConfigPackageInvalidException(detail);
    }

    private record RuleSetHeader(
            UUID id, String code, String name, String description, UUID currentVersionId) {}

    private record VersionHeader(UUID id, String hitPolicy) {}

    private record ExistingRuleSet(UUID id) {}

    private record RuleSetState(String name, String description, Map<String, Object> content) {}

    private record RuleContent(String hitPolicy, String description, List<RuleRowContent> rows) {}

    private record RuleRowContent(
            Integer seq,
            String name,
            Map<String, Object> condition,
            Map<String, Object> outputs,
            Boolean enabled,
            String remark) {
        Integer sequence() {
            return seq;
        }
    }

    private record RuleRow(
            int sequence,
            String name,
            Map<String, Object> condition,
            Map<String, Object> outputs,
            boolean enabled,
            String remark) {}

    private record RuleDefinition(String hitPolicy, String description, List<RuleRow> rows) {}
}
