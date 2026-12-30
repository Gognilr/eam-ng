package com.plant.eam.rule.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.rule.domain.RuleRowDefinition;
import com.plant.eam.rule.domain.RuleSetValidator;
import java.io.InputStream;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile({"dev", "test"})
class DemoRuleSeedRunner implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Ids ids;
    private final Clock clock;
    private final RuleSetTypeCatalog typeCatalog;
    private final RuleSetValidator validator = new RuleSetValidator();

    DemoRuleSeedRunner(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Ids ids,
            Clock clock,
            RuleSetTypeCatalog typeCatalog) {
        this.typeCatalog = typeCatalog;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws Exception {
        List<String> resources =
                List.of(
                        "db/seed/default/rule/DEMO_APPROVAL_FLOW.json",
                        "db/seed/default/rule/ASSET_CHANGE_FLOW.json",
                        "db/seed/default/rule/MOC_LEVEL.json",
                        "db/seed/default/rule/SPEC_RELAY_FLOW.json",
                        "db/seed/default/rule/SPEC_TML_ALERT.json",
                        "db/seed/default/rule/SPEC_LDAR_THRESHOLD.json",
                        "db/seed/default/rule/MOC_FLOW.json",
                        "db/seed/default/rule/PRJ_FLOW.json",
                        "db/seed/default/rule/PRJ_CHANGE_FLOW.json",
                        "db/seed/default/rule/PRJ_SCOPE_CHANGE_FLOW.json",
                        "db/seed/default/rule/KB_DRAWING_FLOW.json",
                        "db/seed/default/rule/RPT_MONTHLY_FLOW.json");
        for (String path : resources) {
            ClassPathResource resource = new ClassPathResource(path);
            try (InputStream input = resource.getInputStream()) {
                for (JsonNode item : objectMapper.readTree(input)) {
                    seed(item);
                }
            }
        }
    }

    private void seed(JsonNode item) throws Exception {
        String typeCode = item.path("code").asString();
        if (jdbcTemplate.queryForObject(
                        "select count(*) from sys.rule_set where type_code = ?",
                        Integer.class,
                        typeCode)
                > 0) {
            return;
        }
        JsonNode content = item.path("content");
        List<RuleRowDefinition> rows = new ArrayList<>();
        for (JsonNode row : content.path("rows")) {
            rows.add(
                    new RuleRowDefinition(
                            ids.newId(),
                            row.path("seq").asInt(),
                            readMap(row.path("condition")),
                            readMap(row.path("outputs"))));
        }
        var requiredOutputs =
                typeCatalog.require(typeCode).outputs().stream()
                        .filter(ModuleRuleOutputDef::required)
                        .map(ModuleRuleOutputDef::key)
                        .toList();
        validator.requireFallback(rows, requiredOutputs);
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID ruleSetId = ids.newId();
        UUID versionId = ids.newId();
        jdbcTemplate.update(
                "insert into sys.rule_set (id, created_at, updated_at, version, type_code, name, description) values (?, ?, ?, 0, ?, ?, ?)",
                ruleSetId,
                now,
                now,
                typeCode,
                item.path("name").asString(),
                "WP-1.0 开发与测试默认规则");
        jdbcTemplate.update(
                "insert into sys.rule_set_version (id, created_at, updated_at, version, rule_set_id, version_no, status, hit_policy, effective_from, published_at, change_note) values (?, ?, ?, 0, ?, 1, 'PUBLISHED', ?, ?, ?, ?)",
                versionId,
                now,
                now,
                ruleSetId,
                content.path("hitPolicy").asString(),
                now,
                now,
                "WP-1.0 开发与测试默认规则");
        for (int index = 0; index < rows.size(); index++) {
            RuleRowDefinition row = rows.get(index);
            JsonNode source = content.path("rows").get(index);
            jdbcTemplate.update(
                    "insert into sys.rule_row (id, created_at, updated_at, version, version_id, seq, name, condition, outputs, enabled) values (?, ?, ?, 0, ?, ?, ?, ?::jsonb, ?::jsonb, true)",
                    row.id(),
                    now,
                    now,
                    versionId,
                    row.sequence(),
                    source.path("name").asString(),
                    objectMapper.writeValueAsString(source.path("condition")),
                    objectMapper.writeValueAsString(source.path("outputs")));
        }
        jdbcTemplate.update(
                "update sys.rule_set set current_version_id = ?, updated_at = ?, version = version + 1 where id = ?",
                versionId,
                now,
                ruleSetId);
    }

    private Map<String, Object> readMap(JsonNode node) throws Exception {
        return objectMapper.readValue(
                objectMapper.writeValueAsString(node), new TypeReference<>() {});
    }
}
