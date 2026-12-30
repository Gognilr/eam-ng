package com.plant.eam.rule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleOutputDef;
import com.plant.eam.common.module.ModuleRuleSetTypeDef;
import com.plant.eam.common.module.RuleHitPolicy;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleConditionResult;
import com.plant.eam.rule.api.RuleEngine;
import com.plant.eam.rule.domain.RuleErrors;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class RuleEngineService implements RuleEngine, com.plant.eam.rule.api.RuleMatchesApi {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ConditionEvaluator conditionEvaluator;
    private final RuleSetTypeCatalog typeCatalog;

    public RuleEngineService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            ConditionEvaluator conditionEvaluator,
            RuleSetTypeCatalog typeCatalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.conditionEvaluator = conditionEvaluator;
        this.typeCatalog = typeCatalog;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<Matches> matchingRows(String typeCode, Facts facts) {
        typeCatalog.require(typeCode);
        var versions =
                jdbcTemplate.queryForList(
                        """
                select v.id from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id
                where s.type_code=? and v.status='PUBLISHED' and v.effective_from<=?
                order by v.effective_from desc,v.version_no desc limit 1
                """,
                        UUID.class,
                        typeCode,
                        OffsetDateTime.now(clock));
        if (versions.isEmpty()) return java.util.Optional.empty();
        UUID version = versions.getFirst();
        try {
            var result = evaluateInternal(typeCode, version, facts, false);
            return java.util.Optional.of(new Matches(version, result.rows()));
        } catch (BizException exception) {
            if (!exception.code().equals(RuleErrors.NO_RULE_MATCHED.code())) throw exception;
            return java.util.Optional.of(new Matches(version, List.of()));
        }
    }

    @Override
    @Transactional
    public java.util.Optional<Decision> suggestion(String typeCode, Facts facts) {
        var versions =
                jdbcTemplate.queryForList(
                        """
                select v.id from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id
                where s.type_code=? and v.status='PUBLISHED' and v.effective_from<=?
                order by v.effective_from desc,v.version_no desc limit 1
                """,
                        UUID.class,
                        typeCode,
                        OffsetDateTime.now(clock));
        if (versions.isEmpty()) return java.util.Optional.empty();
        try {
            return java.util.Optional.of(evaluate(typeCode, versions.getFirst(), facts));
        } catch (BizException unavailable) {
            return java.util.Optional.empty();
        }
    }

    @Override
    @Transactional
    public Map<String, UUID> pin(Collection<String> typeCodes) {
        Map<String, UUID> pinned = new LinkedHashMap<>();
        for (String typeCode : typeCodes) {
            typeCatalog.require(typeCode);
            List<VersionRef> current =
                    jdbcTemplate.query(
                            "select s.id as rule_set_id, v.id as version_id, v.effective_from from sys.rule_set s join sys.rule_set_version v on v.rule_set_id = s.id where s.type_code = ? and v.status = 'PUBLISHED' and v.effective_from <= ? order by v.effective_from desc, v.version_no desc limit 1",
                            (rs, rowNum) ->
                                    new VersionRef(
                                            rs.getObject("rule_set_id", UUID.class),
                                            rs.getObject("version_id", UUID.class),
                                            rs.getObject("effective_from", OffsetDateTime.class)),
                            typeCode,
                            OffsetDateTime.now(clock));
            if (current.isEmpty()) {
                throw new BizException(RuleErrors.VERSION_UNAVAILABLE, typeCode);
            }
            VersionRef active = current.getFirst();
            jdbcTemplate.update(
                    "update sys.rule_set_version set status = 'RETIRED', updated_at = ?, version = version + 1 where rule_set_id = ? and status = 'PUBLISHED' and effective_from < ?",
                    OffsetDateTime.now(clock),
                    active.ruleSetId(),
                    active.effectiveFrom());
            jdbcTemplate.update(
                    "update sys.rule_set set current_version_id = ?, updated_at = ?, version = version + 1 where id = ? and current_version_id is distinct from ?",
                    active.versionId(),
                    OffsetDateTime.now(clock),
                    active.ruleSetId(),
                    active.versionId());
            UUID versionId = active.versionId();
            if (versionId == null) {
                throw new BizException(RuleErrors.VERSION_UNAVAILABLE, typeCode);
            }
            pinned.put(typeCode, versionId);
        }
        return Map.copyOf(pinned);
    }

    @Override
    @Transactional(readOnly = true)
    public Decision evaluate(String typeCode, UUID pinnedVersionId, Facts facts) {
        return evaluateInternal(typeCode, pinnedVersionId, facts, false).decision();
    }

    @Transactional(readOnly = true)
    Decision evaluateDraft(String typeCode, UUID draftVersionId, Facts facts) {
        return evaluateInternal(typeCode, draftVersionId, facts, true).decision();
    }

    @Transactional
    public Decision evaluateAndLog(
            String typeCode, UUID pinnedVersionId, Facts facts, String docType, UUID docId) {
        EvaluationSummary evaluated = evaluateInternal(typeCode, pinnedVersionId, facts, false);
        jdbcTemplate.update(
                connection ->
                        insertDecision(
                                connection,
                                typeCode,
                                evaluated.decision(),
                                evaluated.factsUsed(),
                                docType,
                                docId));
        return evaluated.decision();
    }

    private EvaluationSummary evaluateInternal(
            String typeCode, UUID pinnedVersionId, Facts facts, boolean allowDraft) {
        ModuleRuleSetTypeDef type = typeCatalog.require(typeCode);
        String hitPolicyValue =
                jdbcTemplate
                        .query(
                                "select v.hit_policy from sys.rule_set_version v join sys.rule_set s on s.id = v.rule_set_id where s.type_code = ? and v.id = ? and (v.status in ('PUBLISHED', 'RETIRED') or (v.status = 'DRAFT' and ? = true))",
                                (rs, rowNum) -> rs.getString("hit_policy"),
                                typeCode,
                                pinnedVersionId,
                                allowDraft)
                        .stream()
                        .findFirst()
                        .orElseThrow(
                                () -> new BizException(RuleErrors.VERSION_UNAVAILABLE, typeCode));
        RuleHitPolicy hitPolicy;
        try {
            hitPolicy = RuleHitPolicy.valueOf(hitPolicyValue);
        } catch (IllegalArgumentException exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
        if (!type.allowedHitPolicies().contains(hitPolicy)) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
        List<RuleRow> rows =
                jdbcTemplate.query(
                        "select id, seq, condition::text as condition, outputs::text as outputs from sys.rule_row where version_id = ? and enabled = true and deleted_at is null order by seq",
                        (rs, rowNum) ->
                                new RuleRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getInt("seq"),
                                        readJson(rs.getString("condition")),
                                        readMap(rs.getString("outputs"))),
                        pinnedVersionId);
        List<MatchedRule> matched = new ArrayList<>();
        List<Map<String, Object>> rowTraces = new ArrayList<>();
        Map<String, Object> factsUsed = new LinkedHashMap<>();
        for (RuleRow row : rows) {
            RuleConditionResult result =
                    conditionEvaluator.evaluate(row.condition(), facts, type.facts());
            factsUsed.putAll(result.factsUsed());
            Map<String, Object> rowTrace = new LinkedHashMap<>();
            rowTrace.put("rowId", row.id());
            rowTrace.put("sequence", row.sequence());
            rowTrace.put("matched", result.matched());
            rowTrace.put("conditions", result.trace());
            rowTraces.add(rowTrace);
            if (result.matched()) {
                matched.add(new MatchedRule(row.id(), row.outputs()));
                if (hitPolicy == RuleHitPolicy.FIRST) break;
            }
        }
        if (matched.isEmpty()) throw new BizException(RuleErrors.NO_RULE_MATCHED, typeCode);
        Map<String, Object> outputs = aggregate(hitPolicy, matched, type.outputs());
        requireRequiredOutputs(outputs, type.outputs());
        List<UUID> matchedIds = matched.stream().map(MatchedRule::id).toList();
        Decision decision =
                new Decision(
                        pinnedVersionId,
                        matchedIds,
                        outputs,
                        Map.of("hitPolicy", hitPolicy.name(), "rows", rowTraces));
        return new EvaluationSummary(
                decision, factsUsed, matched.stream().map(MatchedRule::outputs).toList());
    }

    private PreparedStatement insertDecision(
            Connection connection,
            String typeCode,
            Decision decision,
            Map<String, Object> factsUsed,
            String docType,
            UUID docId)
            throws SQLException {
        PreparedStatement statement =
                connection.prepareStatement(
                        "insert into sys.rule_decision_log (doc_type, doc_id, rule_type_code, version_id, matched_row_ids, outputs, facts_digest, evaluated_at) values (?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?)");
        statement.setString(1, docType);
        statement.setObject(2, docId);
        statement.setString(3, typeCode);
        statement.setObject(4, decision.versionId());
        statement.setArray(
                5, connection.createArrayOf("uuid", decision.matchedRowIds().toArray(UUID[]::new)));
        statement.setString(6, writeJson(decision.outputs()));
        statement.setString(7, writeJson(factsUsed));
        statement.setObject(8, OffsetDateTime.now(clock));
        return statement;
    }

    private Map<String, Object> readMap(String value) {
        try {
            return objectMapper.readValue(value, new TypeReference<>() {});
        } catch (Exception exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
    }

    private tools.jackson.databind.JsonNode readJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception exception) {
            throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
        }
    }

    private Map<String, Object> aggregate(
            RuleHitPolicy hitPolicy,
            List<MatchedRule> matched,
            List<ModuleRuleOutputDef> outputDefinitions) {
        if (hitPolicy == RuleHitPolicy.FIRST) return matched.getFirst().outputs();
        if (hitPolicy == RuleHitPolicy.COLLECT) {
            return Map.of("items", matched.stream().map(MatchedRule::outputs).toList());
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        for (ModuleRuleOutputDef definition : outputDefinitions) {
            if (definition.multiple()) {
                Set<Object> values = new LinkedHashSet<>();
                for (MatchedRule row : matched) {
                    Object value = row.outputs().get(definition.key());
                    if (value instanceof Collection<?> collection) values.addAll(collection);
                }
                if (!values.isEmpty()) merged.put(definition.key(), List.copyOf(values));
            } else {
                for (MatchedRule row : matched) {
                    if (row.outputs().containsKey(definition.key())) {
                        merged.put(definition.key(), row.outputs().get(definition.key()));
                        break;
                    }
                }
            }
        }
        return Map.copyOf(merged);
    }

    private void requireRequiredOutputs(
            Map<String, Object> outputs, List<ModuleRuleOutputDef> definitions) {
        for (ModuleRuleOutputDef definition : definitions) {
            if (definition.required() && !outputs.containsKey(definition.key())) {
                throw new BizException(RuleErrors.EVALUATION_DATA_INVALID);
            }
        }
    }

    private record MatchedRule(UUID id, Map<String, Object> outputs) {}

    private record EvaluationSummary(
            Decision decision, Map<String, Object> factsUsed, List<Map<String, Object>> rows) {}

    private record VersionRef(UUID ruleSetId, UUID versionId, OffsetDateTime effectiveFrom) {}

    private record RuleRow(
            UUID id,
            int sequence,
            tools.jackson.databind.JsonNode condition,
            Map<String, Object> outputs) {}

    @Override
    public boolean published(String typeCode) {
        return Boolean.TRUE.equals(
                jdbcTemplate.queryForObject(
                        """
                select exists(select 1 from sys.rule_set s join sys.rule_set_version v on v.rule_set_id=s.id
                    where s.type_code=? and v.status='PUBLISHED' and v.effective_from<=?)
                """,
                        Boolean.class,
                        typeCode,
                        OffsetDateTime.now(clock)));
    }
}
