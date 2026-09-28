package com.plant.eam.rule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.rule.api.Decision;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleEngine;
import com.plant.eam.rule.domain.RuleErrors;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class RuleEngineService implements RuleEngine {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public RuleEngineService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, UUID> pin(Collection<String> typeCodes) {
        Map<String, UUID> pinned = new LinkedHashMap<>();
        for (String typeCode : typeCodes) {
            List<UUID> current =
                    jdbcTemplate.query(
                            "select current_version_id from sys.rule_set where type_code = ?",
                            (rs, rowNum) -> rs.getObject(1, UUID.class),
                            typeCode);
            if (current.isEmpty() || current.getFirst() == null) {
                throw new BizException(RuleErrors.VERSION_UNAVAILABLE, typeCode);
            }
            UUID versionId = current.getFirst();
            Integer published =
                    jdbcTemplate.queryForObject(
                            "select count(*) from sys.rule_set_version where id = ? and status = 'PUBLISHED'",
                            Integer.class,
                            versionId);
            if (published == null || published == 0) {
                throw new BizException(RuleErrors.VERSION_UNAVAILABLE, typeCode);
            }
            pinned.put(typeCode, versionId);
        }
        return Map.copyOf(pinned);
    }

    @Override
    @Transactional(readOnly = true)
    public Decision evaluate(String typeCode, UUID pinnedVersionId, Facts facts) {
        List<RuleRow> rows =
                jdbcTemplate.query(
                        "select id, seq, condition::text, outputs::text from sys.rule_row where version_id = ? and enabled = true order by seq",
                        (rs, rowNum) ->
                                new RuleRow(
                                        rs.getObject("id", UUID.class),
                                        rs.getInt("seq"),
                                        readMap(rs.getString("condition")),
                                        readMap(rs.getString("outputs"))),
                        pinnedVersionId);
        for (RuleRow row : rows) {
            if (matches(row.condition(), facts.values())) {
                return new Decision(
                        pinnedVersionId,
                        List.of(row.id()),
                        row.outputs(),
                        Map.of("sequence", row.sequence(), "matched", true));
            }
        }
        throw new BizException(RuleErrors.NO_RULE_MATCHED, typeCode);
    }

    @Override
    @Transactional
    public Decision evaluateAndLog(
            String typeCode, UUID pinnedVersionId, Facts facts, String docType, UUID docId) {
        Decision decision = evaluate(typeCode, pinnedVersionId, facts);
        jdbcTemplate.update(
                connection ->
                        insertDecision(connection, typeCode, decision, facts, docType, docId));
        return decision;
    }

    private PreparedStatement insertDecision(
            Connection connection,
            String typeCode,
            Decision decision,
            Facts facts,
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
        statement.setString(7, writeJson(facts.values()));
        statement.setObject(8, OffsetDateTime.now(clock));
        return statement;
    }

    private boolean matches(Map<String, Object> condition, Map<String, Object> facts) {
        if (Boolean.TRUE.equals(condition.get("always"))) {
            return true;
        }
        Object field = condition.get("field");
        Object expected = condition.get("value");
        Object actual = facts.get(String.valueOf(field));
        String operator = String.valueOf(condition.get("op"));
        return switch (operator) {
            case "EQ" -> java.util.Objects.equals(actual, expected);
            case "IN" -> expected instanceof List<?> values && values.contains(actual);
            default -> false;
        };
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

    private record RuleRow(
            UUID id, int sequence, Map<String, Object> condition, Map<String, Object> outputs) {}
}
