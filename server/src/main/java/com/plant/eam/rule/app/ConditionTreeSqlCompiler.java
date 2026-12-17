package com.plant.eam.rule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.ConditionSqlCompiler;
import com.plant.eam.rule.api.FieldWhitelist;
import com.plant.eam.rule.api.SqlField;
import com.plant.eam.rule.api.SqlFragment;
import com.plant.eam.rule.domain.RuleErrors;
import com.plant.eam.rule.spi.RulePredicateResolver;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** P2 条件树 SQL 编译器。列来自服务端白名单，条件值只写入参数列表。 */
@Service
public class ConditionTreeSqlCompiler implements ConditionSqlCompiler {

    private final ConditionEvaluator evaluator;
    private final Clock clock;
    private final List<RulePredicateResolver> predicateResolvers;

    public ConditionTreeSqlCompiler(
            ConditionEvaluator evaluator,
            Clock clock,
            List<RulePredicateResolver> predicateResolvers) {
        this.evaluator = evaluator;
        this.clock = clock;
        this.predicateResolvers = List.copyOf(predicateResolvers);
    }

    @Override
    public SqlFragment compile(JsonNode condition, FieldWhitelist fields) {
        evaluator.validate(condition, catalog(fields));
        List<Object> parameters = new ArrayList<>();
        String sql = compileNode(condition, fields, parameters);
        return new SqlFragment(sql, parameters);
    }

    private String compileNode(JsonNode node, FieldWhitelist fields, List<Object> parameters) {
        if (node.has("always")) return "true";
        if (node.has("not")) {
            // 空事实的比较不命中；SQL UNKNOWN 与 FALSE 在规则取反时都应变为 TRUE。
            return "(" + compileNode(node.get("not"), fields, parameters) + " is not true)";
        }
        if (node.has("all") || node.has("any")) {
            String group = node.has("all") ? "all" : "any";
            List<String> children = new ArrayList<>();
            node.get(group).forEach(child -> children.add(compileNode(child, fields, parameters)));
            return "(" + String.join(group.equals("all") ? " and " : " or ", children) + ")";
        }

        String factKey = node.get("fact").asString();
        String operator = node.get("op").asString();
        SqlField field = fields.require(factKey);
        String column = field.column();
        JsonNode value = node.get("value");

        RulePredicateResolver resolver = resolver(field.type(), operator);
        if (resolver != null) {
            var fragment = resolver.compile(factKey, operator, field, decode(value));
            if (fragment.isPresent()) {
                SqlFragment resolved = fragment.get();
                parameters.addAll(resolved.parameters());
                return "(" + resolved.sql() + ")";
            }
            throw unavailable();
        }

        return switch (operator) {
            case "eq" -> bind(column + " = ?", parameters, scalar(field.type(), value));
            case "ne" -> bind(column + " <> ?", parameters, scalar(field.type(), value));
            case "gt" -> bind(column + " > ?", parameters, scalar(field.type(), value));
            case "gte" -> bind(column + " >= ?", parameters, scalar(field.type(), value));
            case "lt", "before" -> bind(column + " < ?", parameters, scalar(field.type(), value));
            case "lte" -> bind(column + " <= ?", parameters, scalar(field.type(), value));
            case "after" -> bind(column + " > ?", parameters, scalar(field.type(), value));
            case "in", "not_in" -> compileSet(column, field.type(), value, operator, parameters);
            case "between" -> compileBetween(column, field.type(), value, parameters);
            case "within_last_days", "within_next_days" ->
                    compileRelativeDays(column, field.type(), value, operator, parameters);
            case "contains" -> bind("strpos(" + column + ", ?) > 0", parameters, value.asString());
            case "starts_with" ->
                    bind("starts_with(" + column + ", ?)", parameters, value.asString());
            case "is_true" -> bind(column + " = ?", parameters, Boolean.TRUE);
            case "is_false" -> bind(column + " = ?", parameters, Boolean.FALSE);
            case "is_empty" -> compileEmpty(column, field.type(), true, parameters);
            case "not_empty" -> compileEmpty(column, field.type(), false, parameters);
            default -> throw unavailable();
        };
    }

    private String compileSet(
            String column,
            RuleFactType type,
            JsonNode values,
            String operator,
            List<Object> parameters) {
        List<String> markers = new ArrayList<>();
        values.forEach(
                value -> {
                    markers.add("?");
                    parameters.add(scalar(type, value));
                });
        String expression =
                column
                        + (operator.equals("in") ? " in (" : " not in (")
                        + String.join(", ", markers)
                        + ")";
        return "(" + expression + ")";
    }

    private String compileBetween(
            String column, RuleFactType type, JsonNode values, List<Object> parameters) {
        parameters.add(scalar(type, values.get(0)));
        parameters.add(scalar(type, values.get(1)));
        return "(" + column + " >= ? and " + column + " <= ?)";
    }

    private String compileRelativeDays(
            String column,
            RuleFactType type,
            JsonNode value,
            String operator,
            List<Object> parameters) {
        long days = value.bigIntegerValue().longValueExact();
        boolean future = operator.equals("within_next_days");
        if (type == RuleFactType.DATE) {
            LocalDate today = LocalDate.now(clock);
            parameters.add(safeAdd(today, future ? 0 : -days, LocalDate.MIN));
            parameters.add(safeAdd(today, future ? days : 0, LocalDate.MAX));
        } else if (type == RuleFactType.DATETIME) {
            Instant now = clock.instant();
            parameters.add(
                    OffsetDateTime.ofInstant(
                            safeAdd(now, future ? 0 : -days, Instant.MIN), clock.getZone()));
            parameters.add(
                    OffsetDateTime.ofInstant(
                            safeAdd(now, future ? days : 0, Instant.MAX), clock.getZone()));
        } else {
            throw unavailable();
        }
        return "(" + column + " >= ? and " + column + " <= ?)";
    }

    private LocalDate safeAdd(LocalDate date, long days, LocalDate boundary) {
        try {
            return date.plusDays(days);
        } catch (RuntimeException exception) {
            return boundary;
        }
    }

    private Instant safeAdd(Instant instant, long days, Instant boundary) {
        try {
            return instant.plusSeconds(Math.multiplyExact(days, 86_400L));
        } catch (RuntimeException exception) {
            return boundary;
        }
    }

    private String compileEmpty(
            String column, RuleFactType type, boolean empty, List<Object> parameters) {
        if (type == RuleFactType.STRING || type == RuleFactType.DICT) {
            parameters.add("");
            return empty
                    ? "(" + column + " is null or " + column + " = ?)"
                    : "(" + column + " is not null and " + column + " <> ?)";
        }
        if (type == RuleFactType.DICT_SET) {
            throw unavailable();
        }
        return column + (empty ? " is null" : " is not null");
    }

    private Object scalar(RuleFactType type, JsonNode value) {
        return switch (type) {
            case NUMBER, MONEY -> new BigDecimal(value.asString());
            case INTEGER -> new BigInteger(value.asString());
            case BOOLEAN -> value.booleanValue();
            case DATE -> LocalDate.parse(value.asString());
            case DATETIME -> OffsetDateTime.parse(value.asString());
            case ORG, LOCATION, CLASS, PERSON -> parseUuid(value.asString());
            case STRING, DICT -> value.asString();
            case DICT_SET -> throw unavailable();
        };
    }

    private UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new BizException(RuleErrors.CONDITION_INVALID, "关系编号必须使用 UUID");
        }
    }

    private Object decode(JsonNode value) {
        if (value == null || value.isNull()) return null;
        if (value.isTextual()) return value.asString();
        if (value.isBoolean()) return value.booleanValue();
        if (value.isIntegralNumber()) return value.bigIntegerValue();
        if (value.isNumber()) return value.decimalValue();
        if (value.isArray()) {
            List<Object> values = new ArrayList<>();
            value.forEach(item -> values.add(decode(item)));
            return List.copyOf(values);
        }
        throw new BizException(RuleErrors.CONDITION_INVALID, "SQL 条件值结构无效");
    }

    private String bind(String sql, List<Object> parameters, Object value) {
        parameters.add(value);
        return sql;
    }

    private RulePredicateResolver resolver(RuleFactType type, String operator) {
        List<RulePredicateResolver> matches =
                predicateResolvers.stream()
                        .filter(candidate -> candidate.supports(type, operator))
                        .toList();
        if (matches.size() > 1) throw new IllegalStateException("规则关系运算 SQL 解析器重复");
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private List<ModuleRuleFactDef> catalog(FieldWhitelist fields) {
        return fields.fields().entrySet().stream()
                .map(
                        entry ->
                                new ModuleRuleFactDef(
                                        entry.getKey(),
                                        entry.getKey(),
                                        entry.getValue().type(),
                                        null,
                                        null,
                                        null,
                                        null))
                .toList();
    }

    private BizException unavailable() {
        return new BizException(RuleErrors.PREDICATE_UNAVAILABLE);
    }
}
