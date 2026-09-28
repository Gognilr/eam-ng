package com.plant.eam.rule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.org.api.OrgUnitRef;
import com.plant.eam.org.api.QualificationApi;
import com.plant.eam.rule.api.ConditionEvaluator;
import com.plant.eam.rule.api.ConditionTrace;
import com.plant.eam.rule.api.Facts;
import com.plant.eam.rule.api.RuleConditionResult;
import com.plant.eam.rule.domain.RuleErrors;
import com.plant.eam.rule.spi.RulePredicateResolver;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/** P2 条件树校验器和内存解释器。 */
@Service
public class ConditionTreeEvaluator implements ConditionEvaluator {

    private static final Set<String> EMPTY_OPERATORS = Set.of("is_empty", "not_empty");
    private static final Set<String> VALUELESS_OPERATORS = Set.of("is_true", "is_false");
    private static final Map<RuleFactType, Set<String>> OPERATORS = operators();

    private final Clock clock;
    private final List<RulePredicateResolver> predicateResolvers;
    private final OrgQueryApi orgQueryApi;
    private final QualificationApi qualificationApi;

    @Autowired
    public ConditionTreeEvaluator(
            Clock clock,
            List<RulePredicateResolver> predicateResolvers,
            OrgQueryApi orgQueryApi,
            QualificationApi qualificationApi) {
        this.clock = clock;
        this.predicateResolvers = List.copyOf(predicateResolvers);
        this.orgQueryApi = orgQueryApi;
        this.qualificationApi = qualificationApi;
    }

    public ConditionTreeEvaluator(Clock clock, List<RulePredicateResolver> predicateResolvers) {
        this(clock, predicateResolvers, null, null);
    }

    @Override
    public void validate(JsonNode condition, List<ModuleRuleFactDef> catalog) {
        Map<String, ModuleRuleFactDef> facts = catalog(catalog);
        validateNode(condition, facts);
    }

    @Override
    public RuleConditionResult evaluate(
            JsonNode condition, Facts facts, List<ModuleRuleFactDef> catalog) {
        validate(condition, catalog);
        Evaluation evaluation = evaluateNode(condition, facts, catalog(catalog));
        return new RuleConditionResult(
                evaluation.matched(), evaluation.trace(), evaluation.factsUsed());
    }

    private Evaluation evaluateNode(
            JsonNode condition, Facts facts, Map<String, ModuleRuleFactDef> catalog) {
        if (condition.has("always")) {
            return new Evaluation(true, List.of(), Map.of());
        }
        if (condition.has("not")) {
            Evaluation child = evaluateNode(condition.get("not"), facts, catalog);
            return new Evaluation(!child.matched(), child.trace(), child.factsUsed());
        }
        if (condition.has("all") || condition.has("any")) {
            String group = condition.has("all") ? "all" : "any";
            List<Evaluation> children = new ArrayList<>();
            condition
                    .get(group)
                    .forEach(child -> children.add(evaluateNode(child, facts, catalog)));
            boolean matched =
                    group.equals("all")
                            ? children.stream().allMatch(Evaluation::matched)
                            : children.stream().anyMatch(Evaluation::matched);
            return combine(matched, children);
        }

        String factKey = condition.get("fact").asString();
        String operator = condition.get("op").asString();
        ModuleRuleFactDef factDef = catalog.get(factKey);
        Object actual = facts.values().get(factKey);
        Object expected = condition.has("value") ? decode(condition.get("value")) : null;
        boolean matched = evaluateLeaf(factDef.type(), factKey, operator, actual, expected, facts);
        Map<String, Object> factsUsed = new LinkedHashMap<>();
        factsUsed.put(factKey, actual);
        return new Evaluation(
                matched,
                List.of(new ConditionTrace(factKey, operator, actual, expected, matched)),
                factsUsed);
    }

    private void validateNode(JsonNode node, Map<String, ModuleRuleFactDef> catalog) {
        if (node == null || !node.isObject()) {
            throw invalid("条件节点必须是对象");
        }
        if (node.has("always")) {
            if (node.size() != 1
                    || !node.get("always").isBoolean()
                    || !node.get("always").booleanValue()) {
                throw invalid("恒真节点只能是 {always:true}");
            }
            return;
        }
        if (node.has("all") || node.has("any")) {
            if (node.size() != 1) {
                throw invalid("组合条件不能带额外字段");
            }
            String group = node.has("all") ? "all" : "any";
            JsonNode children = node.get(group);
            if (!children.isArray() || children.isEmpty()) {
                throw invalid("组合条件至少需要一个子条件");
            }
            children.forEach(child -> validateNode(child, catalog));
            return;
        }
        if (node.has("not")) {
            if (node.size() != 1) {
                throw invalid("非条件不能带额外字段");
            }
            validateNode(node.get("not"), catalog);
            return;
        }
        validateLeaf(node, catalog);
    }

    private void validateLeaf(JsonNode node, Map<String, ModuleRuleFactDef> catalog) {
        if (!node.has("fact") || !node.get("fact").isTextual()) {
            throw invalid("叶子条件缺少事实编码");
        }
        if (!node.has("op") || !node.get("op").isTextual()) {
            throw invalid("叶子条件缺少运算符");
        }
        String key = node.get("fact").asString();
        String operator = node.get("op").asString();
        ModuleRuleFactDef fact = catalog.get(key);
        if (fact == null) {
            throw invalid("条件事实未在类型目录中声明");
        }
        if (!OPERATORS.getOrDefault(fact.type(), Set.of()).contains(operator)) {
            throw invalid("运算符不适用于事实类型");
        }
        boolean valueless =
                EMPTY_OPERATORS.contains(operator) || VALUELESS_OPERATORS.contains(operator);
        if (valueless
                ? node.size() != 2 // hardcode-ok: P2 无值条件语法固定由事实与运算符组成
                        || node.has("value")
                : node.size() != 3 || !node.has("value")) { // hardcode-ok: P2 条件叶子节点字段数由语法固定
            throw invalid("叶子条件字段与运算符不匹配");
        }
        if (!valueless) {
            validateValue(fact.type(), operator, node.get("value"));
        }
    }

    private void validateValue(RuleFactType type, String operator, JsonNode value) {
        if (Set.of("in", "not_in", "contains_any", "contains_all").contains(operator)) {
            if (!value.isArray() || value.isEmpty()) {
                throw invalid("集合运算需要非空数组值");
            }
            for (JsonNode item : value) validateScalar(type, operator, item);
            return;
        }
        if (operator.equals("between")) {
            if (!value.isArray() || value.size() != 2) { // hardcode-ok: P2 between 运算固定使用下限和上限两个值
                throw invalid("between 需要包含两端的二元数组");
            }
            validateScalar(type, operator, value.get(0));
            validateScalar(type, operator, value.get(1));
            return;
        }
        if (operator.equals("within_last_days") || operator.equals("within_next_days")) {
            if (!value.isIntegralNumber() || value.bigIntegerValue().signum() < 0) {
                throw invalid("相对日期运算需要非负整数天数");
            }
            return;
        }
        validateScalar(type, operator, value);
    }

    private void validateScalar(RuleFactType type, String operator, JsonNode value) {
        if (value == null || value.isNull()) {
            throw invalid("条件比较值不能为 null");
        }
        boolean valid =
                switch (type) {
                    case STRING, DICT, ORG, LOCATION, CLASS, PERSON -> value.isTextual();
                    case DICT_SET -> value.isTextual();
                    case NUMBER, MONEY -> value.isNumber();
                    case INTEGER -> value.isIntegralNumber();
                    case BOOLEAN -> value.isBoolean();
                    case DATE -> validDate(value);
                    case DATETIME -> validDateTime(value);
                };
        if (!valid) {
            throw invalid("比较值与事实类型不匹配");
        }
        if (type == RuleFactType.NUMBER
                || type == RuleFactType.MONEY
                || type == RuleFactType.INTEGER) {
            try {
                new BigDecimal(value.asString());
            } catch (NumberFormatException exception) {
                throw invalid("数字比较值无效");
            }
        }
    }

    private boolean evaluateLeaf(
            RuleFactType type,
            String factKey,
            String operator,
            Object actual,
            Object expected,
            Facts facts) {
        if (operator.equals("is_empty")) {
            return empty(actual);
        }
        if (operator.equals("not_empty")) {
            return !empty(actual);
        }
        if (actual == null) {
            return false;
        }
        RulePredicateResolver resolver = resolver(type, operator);
        if (resolver != null) {
            return resolver.evaluate(factKey, actual, expected, facts);
        }
        if (isOrganizationPredicate(type, operator)) {
            return evaluateOrganizationPredicate(operator, actual, expected);
        }
        if (type == RuleFactType.PERSON
                && Set.of("has_duty", "has_qualification").contains(operator)) {
            return evaluatePersonPredicate(operator, actual, expected, facts);
        }
        return switch (operator) {
            case "eq" -> equal(type, actual, expected);
            case "ne" -> !equal(type, actual, expected);
            case "in" -> list(expected).stream().anyMatch(value -> equal(type, actual, value));
            case "not_in" -> list(expected).stream().noneMatch(value -> equal(type, actual, value));
            case "contains" -> stringValue(actual).contains(stringValue(expected));
            case "starts_with" -> stringValue(actual).startsWith(stringValue(expected));
            case "contains_any" ->
                    values(actual).stream().anyMatch(value -> list(expected).contains(value));
            case "contains_all" -> values(actual).containsAll(list(expected));
            case "gt" -> compare(type, actual, expected) > 0;
            case "gte" -> compare(type, actual, expected) >= 0;
            case "lt" -> compare(type, actual, expected) < 0;
            case "lte" -> compare(type, actual, expected) <= 0;
            case "between" ->
                    compare(type, actual, list(expected).get(0)) >= 0
                            && compare(type, actual, list(expected).get(1)) <= 0;
            case "before" -> compare(type, actual, expected) < 0;
            case "after" -> compare(type, actual, expected) > 0;
            case "within_last_days" -> withinDays(type, actual, expected, false);
            case "within_next_days" -> withinDays(type, actual, expected, true);
            case "is_true" -> Boolean.TRUE.equals(actual);
            case "is_false" -> Boolean.FALSE.equals(actual);
            default -> throw new BizException(RuleErrors.PREDICATE_UNAVAILABLE);
        };
    }

    private boolean evaluateOrganizationPredicate(String operator, Object actual, Object expected) {
        if (orgQueryApi == null) {
            throw new BizException(RuleErrors.PREDICATE_UNAVAILABLE);
        }
        OrgUnitRef unit = resolveUnit(actual);
        String code = stringValue(expected);
        return switch (operator) {
            case "has_tag" -> orgQueryApi.hasTag(unit.id(), code);
            case "has_type" -> orgQueryApi.hasType(unit.id(), code);
            case "under" -> orgQueryApi.isUnder(unit.id(), resolveUnit(expected).id());
            default -> throw new BizException(RuleErrors.PREDICATE_UNAVAILABLE);
        };
    }

    private boolean evaluatePersonPredicate(
            String operator, Object actual, Object expected, Facts facts) {
        UUID personId = uuid(actual);
        String code = stringValue(expected);
        if (operator.equals("has_duty")) {
            if (orgQueryApi == null) {
                throw new BizException(RuleErrors.PREDICATE_UNAVAILABLE);
            }
            return orgQueryApi.hasDuty(personId, code);
        }
        if (qualificationApi == null) {
            throw new BizException(RuleErrors.PREDICATE_UNAVAILABLE);
        }
        UUID locationId = optionalUuid(facts.values().get("location.id"));
        return qualificationApi.isValid(personId, code, LocalDate.now(clock), locationId);
    }

    private OrgUnitRef resolveUnit(Object value) {
        if (value instanceof UUID id) {
            return orgQueryApi.unit(id);
        }
        String code = stringValue(value);
        try {
            return orgQueryApi.unit(UUID.fromString(code));
        } catch (IllegalArgumentException exception) {
            return orgQueryApi
                    .unitByCode(code)
                    .orElseThrow(() -> new BizException(RuleErrors.CONDITION_INVALID, "组织编码无效"));
        }
    }

    private boolean withinDays(RuleFactType type, Object actual, Object expected, boolean future) {
        long days = integer(expected);
        if (type == RuleFactType.DATE) {
            LocalDate value = date(actual);
            LocalDate today = LocalDate.now(clock);
            return future
                    ? !value.isBefore(today) && !value.isAfter(safeAdd(today, days, LocalDate.MAX))
                    : !value.isBefore(safeAdd(today, -days, LocalDate.MIN))
                            && !value.isAfter(today);
        }
        Instant value = instant(actual);
        Instant now = clock.instant();
        return future
                ? !value.isBefore(now) && !value.isAfter(safeAdd(now, days, Instant.MAX))
                : !value.isBefore(safeAdd(now, -days, Instant.MIN)) && !value.isAfter(now);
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

    private boolean equal(RuleFactType type, Object actual, Object expected) {
        return switch (type) {
            case NUMBER, INTEGER, MONEY -> number(actual).compareTo(number(expected)) == 0;
            case DATE -> date(actual).equals(date(expected));
            case DATETIME -> instant(actual).equals(instant(expected));
            case ORG -> resolveUnit(actual).id().equals(resolveUnit(expected).id());
            case PERSON -> uuid(actual).equals(uuid(expected));
            case BOOLEAN -> Boolean.valueOf(String.valueOf(actual)).equals(expected);
            default -> String.valueOf(actual).equals(String.valueOf(expected));
        };
    }

    private int compare(RuleFactType type, Object actual, Object expected) {
        return switch (type) {
            case NUMBER, INTEGER, MONEY -> number(actual).compareTo(number(expected));
            case DATE -> date(actual).compareTo(date(expected));
            case DATETIME -> instant(actual).compareTo(instant(expected));
            default -> throw invalid("事实类型不支持顺序比较");
        };
    }

    private Map<String, ModuleRuleFactDef> catalog(List<ModuleRuleFactDef> facts) {
        Map<String, ModuleRuleFactDef> result = new HashMap<>();
        for (ModuleRuleFactDef fact : facts) {
            if (fact == null
                    || fact.key() == null
                    || fact.key().isBlank()
                    || fact.type() == null
                    || result.putIfAbsent(fact.key(), fact) != null) {
                throw invalid("事实目录存在空值或重复编码");
            }
        }
        return Map.copyOf(result);
    }

    private Object decode(JsonNode node) {
        if (node == null || node.isNull()) return null;
        if (node.isTextual()) return node.asString();
        if (node.isBoolean()) return node.booleanValue();
        if (node.isIntegralNumber()) return node.bigIntegerValue();
        if (node.isNumber()) return node.decimalValue();
        if (node.isArray()) {
            List<Object> values = new ArrayList<>();
            node.forEach(value -> values.add(decode(value)));
            return List.copyOf(values);
        }
        if (node.isObject()) {
            Map<String, Object> values = new LinkedHashMap<>();
            node.properties()
                    .forEach(entry -> values.put(entry.getKey(), decode(entry.getValue())));
            return Collections.unmodifiableMap(values);
        }
        throw invalid("条件值类型无效");
    }

    private boolean empty(Object value) {
        return value == null
                || value instanceof String text && text.isEmpty()
                || value instanceof java.util.Collection<?> collection && collection.isEmpty();
    }

    private List<?> list(Object value) {
        if (value instanceof List<?> list) return list;
        throw invalid("条件值不是数组");
    }

    private Set<?> values(Object value) {
        if (value instanceof Set<?> set) return set;
        if (value instanceof java.util.Collection<?> collection) return Set.copyOf(collection);
        throw invalid("事实值不是集合");
    }

    private BigDecimal number(Object value) {
        if (!(value instanceof Number)) throw invalid("事实值不是数字");
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException exception) {
            throw invalid("事实值不是有效数字");
        }
    }

    private LocalDate date(Object value) {
        try {
            return value instanceof LocalDate date ? date : LocalDate.parse(stringValue(value));
        } catch (RuntimeException exception) {
            throw invalid("日期事实值格式无效");
        }
    }

    private Instant instant(Object value) {
        try {
            if (value instanceof Instant instant) return instant;
            if (value instanceof OffsetDateTime dateTime) return dateTime.toInstant();
            return OffsetDateTime.parse(stringValue(value)).toInstant();
        } catch (RuntimeException exception) {
            throw invalid("日期时间事实值格式无效");
        }
    }

    private long integer(Object value) {
        try {
            return number(value).longValueExact();
        } catch (ArithmeticException exception) {
            throw invalid("天数必须是整数");
        }
    }

    private UUID uuid(Object value) {
        if (value instanceof UUID id) return id;
        try {
            return UUID.fromString(stringValue(value));
        } catch (IllegalArgumentException exception) {
            throw invalid("编号格式无效");
        }
    }

    private UUID optionalUuid(Object value) {
        if (value == null) return null;
        try {
            return uuid(value);
        } catch (BizException exception) {
            return null;
        }
    }

    private String stringValue(Object value) {
        if (value instanceof String text) return text;
        if (value instanceof UUID id) return id.toString();
        return String.valueOf(value);
    }

    private boolean validDate(JsonNode value) {
        if (!value.isTextual()) return false;
        try {
            LocalDate.parse(value.asString());
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private boolean validDateTime(JsonNode value) {
        if (!value.isTextual()) return false;
        try {
            OffsetDateTime.parse(value.asString());
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private RulePredicateResolver resolver(RuleFactType type, String operator) {
        List<RulePredicateResolver> matches =
                predicateResolvers.stream()
                        .filter(candidate -> candidate.supports(type, operator))
                        .toList();
        if (matches.size() > 1) {
            throw new IllegalStateException("规则关系运算解析器重复");
        }
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private boolean isOrganizationPredicate(RuleFactType type, String operator) {
        return type == RuleFactType.ORG
                && Set.of("under", "has_type", "has_tag").contains(operator);
    }

    private Evaluation combine(boolean matched, List<Evaluation> children) {
        List<ConditionTrace> trace = new ArrayList<>();
        Map<String, Object> factsUsed = new LinkedHashMap<>();
        for (Evaluation child : children) {
            trace.addAll(child.trace());
            factsUsed.putAll(child.factsUsed());
        }
        return new Evaluation(matched, List.copyOf(trace), factsUsed);
    }

    private BizException invalid(String detail) {
        return new BizException(RuleErrors.CONDITION_INVALID, detail);
    }

    private static Map<RuleFactType, Set<String>> operators() {
        Map<RuleFactType, Set<String>> result = new EnumMap<>(RuleFactType.class);
        result.put(
                RuleFactType.STRING,
                Set.of(
                        "eq",
                        "ne",
                        "in",
                        "not_in",
                        "contains",
                        "starts_with",
                        "is_empty",
                        "not_empty"));
        result.put(RuleFactType.DICT, Set.of("eq", "ne", "in", "not_in", "is_empty", "not_empty"));
        result.put(
                RuleFactType.DICT_SET,
                Set.of("contains_any", "contains_all", "is_empty", "not_empty"));
        Set<String> numeric =
                Set.of("eq", "ne", "gt", "gte", "lt", "lte", "between", "is_empty", "not_empty");
        result.put(RuleFactType.NUMBER, numeric);
        result.put(RuleFactType.INTEGER, numeric);
        result.put(RuleFactType.MONEY, numeric);
        result.put(RuleFactType.BOOLEAN, Set.of("is_true", "is_false"));
        result.put(
                RuleFactType.DATE,
                Set.of(
                        "before",
                        "after",
                        "between",
                        "within_last_days",
                        "within_next_days",
                        "is_empty",
                        "not_empty"));
        result.put(RuleFactType.DATETIME, result.get(RuleFactType.DATE));
        result.put(
                RuleFactType.ORG,
                Set.of("eq", "in", "under", "has_type", "has_tag", "is_empty", "not_empty"));
        result.put(RuleFactType.LOCATION, Set.of("eq", "in", "under", "is_empty", "not_empty"));
        result.put(RuleFactType.CLASS, Set.of("eq", "in", "under"));
        result.put(
                RuleFactType.PERSON,
                Set.of("eq", "in", "has_duty", "has_qualification", "is_empty", "not_empty"));
        return Map.copyOf(result);
    }

    private record Evaluation(
            boolean matched, List<ConditionTrace> trace, Map<String, Object> factsUsed) {}
}
