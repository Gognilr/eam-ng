package com.plant.eam.asset.app;

import com.plant.eam.attr.api.TemplateVersionRef;
import com.plant.eam.common.imports.*;
import java.math.BigDecimal;
import java.util.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.*;

/** 主数据标准 §12：T06/T07 仅读取当前发布的可导入父字段；成对参数按侧展开。 */
final class EquipmentImportTemplate {
    private EquipmentImportTemplate() {}

    private record Field(JsonNode spec, String code, String side, String label) {
        String key() {
            return "attr." + code + (side == null ? "" : "." + side);
        }

        String type() {
            return spec.path("type").asText();
        }

        boolean multiple() {
            return spec.path("multiple").asBoolean(false);
        }
    }

    private static List<Field> fields(TemplateVersionRef template) {
        var fields = new ArrayList<Field>();
        for (var spec : template.definition().path("fields")) {
            if (!spec.path("importable").asBoolean(false)
                    || "FILE".equals(spec.path("type").asText())) continue;
            String code = spec.path("code").asText(), name = spec.path("name").asText();
            var sides = spec.path("paired").path("sides");
            if (sides.isArray()) {
                for (var side : sides)
                    fields.add(
                            new Field(
                                    spec,
                                    code,
                                    side.path("code").asText(),
                                    name + "（" + side.path("name").asText() + "）"));
            } else fields.add(new Field(spec, code, null, name));
        }
        return fields;
    }

    static List<ImportColumn> columns(TemplateVersionRef template, boolean initial) {
        return fields(template).stream()
                .map(
                        f ->
                                new ImportColumn(
                                        f.key(),
                                        f.label(),
                                        f.multiple()
                                                ? ImportValueType.TEXT
                                                : switch (f.type()) {
                                                    case "DATE" -> ImportValueType.DATE;
                                                    case "DATETIME" -> ImportValueType.DATETIME;
                                                    case "INTEGER" -> ImportValueType.INTEGER;
                                                    case "NUMBER" -> ImportValueType.DECIMAL;
                                                    case "BOOLEAN" -> ImportValueType.BOOLEAN;
                                                    case "DICT", "ENUM" -> ImportValueType.CODE;
                                                    default -> ImportValueType.TEXT;
                                                },
                                        initial && f.spec().path("required").asBoolean(false),
                                        text(f.spec(), "unit"),
                                        text(f.spec(), "dictType"),
                                        f.multiple() ? "多个值以英文分号分隔" : "按当前子类模板填写，维护时空白保留原值"))
                .toList();
    }

    private static String text(JsonNode field, String key) {
        var value = field.get(key);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    /** 仅覆盖明确填写且在模板内的值，不允许透传未声明键或文件编号。 */
    static boolean apply(
            TemplateVersionRef template,
            ImportRow row,
            ObjectNode attrs,
            List<ImportFieldError> errors) {
        boolean supplied = false;
        for (var f : fields(template)) {
            Object raw = row.values().get(f.key());
            if (raw == null || raw.toString().isBlank()) continue;
            supplied = true;
            try {
                String text = raw.toString().strip();
                JsonNode value;
                if (f.multiple()) {
                    var values = JsonNodeFactory.instance.arrayNode();
                    for (String part : text.split(";", -1)) {
                        if (part.isBlank()) throw new IllegalArgumentException();
                        values.add(value(f.type(), part.strip()));
                    }
                    value = values;
                } else value = value(f.type(), text);
                if (f.side() == null) attrs.set(f.code(), value);
                else {
                    ObjectNode target =
                            attrs.get(f.code()) instanceof ObjectNode obj
                                    ? obj
                                    : attrs.putObject(f.code());
                    target.set(f.side(), value);
                }
            } catch (IllegalArgumentException e) {
                errors.add(new ImportFieldError(f.key(), f.label() + "的填写格式不正确"));
            }
        }
        return supplied;
    }

    private static JsonNode value(String type, String value) {
        var factory = JsonNodeFactory.instance;
        return switch (type) {
            case "NUMBER" -> numeric(value, false);
            case "INTEGER" -> numeric(value, true);
            case "BOOLEAN" -> factory.booleanNode(parseBoolean(value));
            default -> factory.textNode(value);
        };
    }

    private static JsonNode numeric(String value, boolean integer) {
        var decimal = new BigDecimal(value).stripTrailingZeros();
        var factory = JsonNodeFactory.instance;
        if (decimal.scale() <= 0) {
            try {
                long whole = decimal.longValueExact();
                return whole >= Integer.MIN_VALUE && whole <= Integer.MAX_VALUE
                        ? factory.numberNode((int) whole)
                        : factory.numberNode(whole);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException();
            }
        }
        double floating = decimal.doubleValue();
        if (integer
                || !Double.isFinite(floating)
                || BigDecimal.valueOf(floating).compareTo(decimal) != 0)
            throw new IllegalArgumentException();
        return factory.numberNode(floating);
    }

    static boolean parseBoolean(String text) {
        return switch (text.toLowerCase(Locale.ROOT)) {
            case "true", "是", "1" -> true;
            case "false", "否", "0" -> false;
            default -> throw new IllegalArgumentException();
        };
    }
}
