package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentLedgerPage.LedgerField;
import com.plant.eam.asset.api.EquipmentLedgerSearch;
import com.plant.eam.attr.api.EquipmentLedgerFieldsApi.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.ModuleRuleFactDef;
import com.plant.eam.common.module.RuleFactType;
import com.plant.eam.rule.api.ConditionEvaluator;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** P2 §1.1 / P3 §2.4。只将服务端认可的比较和投影作为数据交给同一条台账 SQL。 */
record EquipmentLedgerParameters(List<LedgerField> fields, String bindings) {
    private static final String PREFIX = "equipment.attr.";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, String>> VALUES = new TypeReference<>() {};

    static Map<String, String> values(String values) {
        return values == null ? Map.of() : JSON.readValue(values, VALUES);
    }

    private record Binding(
            String field,
            String[] path,
            String kind,
            Set<UUID> versions,
            Set<String> choices,
            String op,
            Object arg,
            int slot) {}

    static EquipmentLedgerParameters prepare(
            EquipmentLedgerSearch request, Catalog catalog, ConditionEvaluator rules) {
        var columns = request.columns() == null ? List.<String>of() : request.columns();
        var sorts = request.sort() == null ? List.<String>of() : request.sort();
        if (request.versionId() != null && !request.versionId().equals(catalog.versionId()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        if (request.versionId() == null
                && (!columns.isEmpty() || !sorts.isEmpty() || request.condition() != null))
            throw invalid();
        var index = new HashMap<String, Field>();
        var visible = new LinkedHashMap<String, LedgerField>();
        var facts = new ArrayList<ModuleRuleFactDef>();
        for (var field : catalog.fields()) {
            var i = field.index();
            index.put(i.fieldPath(), field);
            var type =
                    switch (i.dataType()) {
                        case "TEXT", "TEXTAREA" -> RuleFactType.STRING;
                        case "ENUM", "DICT" -> RuleFactType.DICT;
                        case "BOOLEAN", "NUMBER", "INTEGER", "DATE", "DATETIME" ->
                                RuleFactType.valueOf(i.dataType());
                        default -> throw invalid();
                    };
            if (i.searchable())
                facts.add(
                        new ModuleRuleFactDef(
                                PREFIX + i.fieldPath(),
                                i.label(),
                                type,
                                i.dictType(),
                                null,
                                null,
                                null));
            visible.put(
                    i.fieldPath(),
                    new LedgerField(
                            i.fieldPath(),
                            i.label(),
                            i.dataType(),
                            i.unitCode(),
                            i.dictType(),
                            field.options(),
                            i.searchable(),
                            i.listable(),
                            i.searchable() ? operators(type) : List.of()));
        }
        var bindings = new ArrayList<Binding>();
        Set<String> selected = new HashSet<>();
        for (String key : columns) {
            if (!selected.add(key)) throw invalid();
            bindings.add(display(index.get(key), "column", 0));
        }
        Set<String> ordered = new HashSet<>();
        for (String order : sorts) {
            if (order == null) throw invalid();
            String[] parts = order.split(",", -1);
            // hardcode-ok: 04 §6 固定为路径和排序方向两段。
            if (parts.length != 2
                    || !Set.of("asc", "desc").contains(parts[1])
                    || !ordered.add(parts[0])) throw invalid();
            bindings.add(display(index.get(parts[0]), parts[1], ordered.size()));
        }
        if (request.condition() != null) {
            comparisons(request.condition(), rules, facts, index, visible, bindings);
        }
        return new EquipmentLedgerParameters(
                List.copyOf(visible.values()), JSON.writeValueAsString(bindings));
    }

    private static void comparisons(
            JsonNode condition,
            ConditionEvaluator rules,
            List<ModuleRuleFactDef> facts,
            Map<String, Field> index,
            Map<String, LedgerField> visible,
            List<Binding> bindings) {
        if (!condition.path("all").isArray()) throw invalid();
        for (var leaf : condition.path("all")) {
            if (!leaf.path("fact").isString()
                    || !leaf.path("op").isString()
                    || !leaf.get("fact").asString().startsWith(PREFIX)) throw invalid();
        }
        try {
            rules.validate(condition, facts);
        } catch (BizException invalidCondition) {
            throw invalid();
        }
        for (var leaf : condition.path("all")) {
            String key = leaf.get("fact").asString().substring(PREFIX.length());
            String op = leaf.get("op").asString();
            var field = index.get(key);
            if (field == null
                    || !field.index().searchable()
                    || !visible.get(key).operators().contains(op)) throw invalid();
            var value = leaf.get("value");
            if (value != null) {
                if (value.isArray()) for (var item : value) check(field, item);
                else check(field, value);
            }
            Object arg = value;
            if ("DATETIME".equals(field.index().dataType())) {
                arg =
                        value.isArray()
                                ? List.of(epoch(value.get(0)), epoch(value.get(1)))
                                : epoch(value);
            }
            bindings.add(
                    new Binding(
                            key,
                            key.split("\\."),
                            field.index().dataType(),
                            field.searchableVersions(),
                            field.options().keySet(),
                            op,
                            arg,
                            0));
        }
    }

    private static Binding display(Field field, String op, int slot) {
        if (field == null || !field.index().listable()) throw invalid();
        String key = field.index().fieldPath();
        return new Binding(
                key,
                key.split("\\."),
                field.index().dataType(),
                field.listableVersions(),
                field.options().keySet(),
                op,
                null,
                slot);
    }

    private static List<String> operators(RuleFactType type) {
        return switch (type) {
            case STRING -> List.of("eq", "ne", "in", "not_in", "contains", "starts_with");
            case DICT -> List.of("eq", "ne", "in", "not_in");
            case NUMBER, INTEGER -> List.of("eq", "ne", "gt", "gte", "lt", "lte", "between");
            case BOOLEAN -> List.of("is_true", "is_false");
            case DATE, DATETIME -> List.of("before", "after", "between");
            default -> throw invalid();
        };
    }

    // 与 SQL 的秒和小数部分一致，避免异时区比较字符串或丢失纳秒。
    private static BigDecimal epoch(JsonNode value) {
        var instant = OffsetDateTime.parse(value.asString()).toInstant();
        return BigDecimal.valueOf(instant.getEpochSecond())
                .add(BigDecimal.valueOf(instant.getNano(), 9));
    }

    private static void check(Field field, JsonNode value) {
        if (value.isString() && value.asString().indexOf('\0') >= 0) throw invalid();
        if ("ENUM".equals(field.index().dataType())
                && !field.options().containsKey(value.asString())) throw invalid();
        if (value.isNumber()) {
            var n = value.decimalValue();
            // hardcode-ok: PostgreSQL numeric 整数位与小数位的物理上限。
            if ((long) n.precision() - n.scale() > 131072 || n.scale() > 16383) throw invalid();
        }
    }

    private static BizException invalid() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }
}
