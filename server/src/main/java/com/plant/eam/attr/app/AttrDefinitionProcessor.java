package com.plant.eam.attr.app;

import com.plant.eam.attr.api.FieldIndexEntry;
import com.plant.eam.attr.api.FieldValidationError;
import com.plant.eam.attr.api.ValidationResult;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.config.api.DictionaryTypeView;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 解析、校验并索引属性模板定义。 */
@Component
final class AttrDefinitionProcessor {

    private static final int UNIT_CODE_MAX_LENGTH = 20; // 规格：P3 第 2.5 节 unit_code varchar(20)
    private static final Pattern FIELD_CODE = Pattern.compile("^[a-z][A-Za-z0-9]*$");
    private static final Pattern CONTAINER_CODE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*$");
    private static final Set<String> TYPES =
            Set.of(
                    "TEXT",
                    "TEXTAREA",
                    "NUMBER",
                    "INTEGER",
                    "DATE",
                    "DATETIME",
                    "BOOLEAN",
                    "ENUM",
                    "DICT",
                    "REF_EQUIPMENT",
                    "REF_LOCATION",
                    "REF_ORG",
                    "REF_PERSON",
                    "FILE");
    private static final Set<String> ENUM_OR_DICT = Set.of("ENUM", "DICT");
    private static final Set<String> NUMERIC = Set.of("NUMBER", "INTEGER");
    private static final Set<String> SCOPES = Set.of("FIELD", "SUBTABLE", "RECORD");

    private final ObjectMapper objectMapper;
    private final DictionaryApi dictionaryApi;

    AttrDefinitionProcessor(ObjectMapper objectMapper, DictionaryApi dictionaryApi) {
        this.objectMapper = objectMapper;
        this.dictionaryApi = dictionaryApi;
    }

    List<String> definitionErrors(JsonNode definition) {
        List<String> errors = new ArrayList<>();
        if (definition == null || !definition.isObject()) {
            return List.of("定义必须是 JSON 对象");
        }
        JsonNode groupsNode = definition.get("groups");
        JsonNode fieldsNode = definition.get("fields");
        JsonNode subtablesNode = definition.get("subtables");
        JsonNode recordTypesNode = definition.get("recordTypes");
        List<JsonNode> groups = elements(groupsNode, "groups", errors, false);
        List<JsonNode> fields = elements(fieldsNode, "fields", errors, true);
        List<JsonNode> subtables = elements(subtablesNode, "subtables", errors, false);
        List<JsonNode> recordTypes = elements(recordTypesNode, "recordTypes", errors, false);
        Set<String> groupCodes = new HashSet<>();
        for (JsonNode group : groups) {
            String code = text(group, "code");
            if (!containerCode(code) || !groupCodes.add(code)) {
                errors.add("分组编码为空、格式无效或重复");
            }
            requireText(group, "name", 100, "分组名称", errors);
        }
        validateFields(fields, groupCodes, false, "fields", errors);
        Set<String> subtableCodes = new HashSet<>();
        for (JsonNode subtable : subtables) {
            String code = text(subtable, "code");
            if (!containerCode(code) || !subtableCodes.add(code)) {
                errors.add("子表编码为空、格式无效或重复");
            }
            requireText(subtable, "name", 100, "子表名称", errors);
            List<JsonNode> nestedFields = elements(subtable.get("fields"), "子表字段", errors, true);
            validateFields(nestedFields, Set.of(), true, "subtables." + code, errors);
        }
        Set<String> recordCodes = new HashSet<>();
        for (JsonNode recordType : recordTypes) {
            String code = text(recordType, "code");
            if (!containerCode(code) || !recordCodes.add(code)) {
                errors.add("履历类型编码为空、格式无效或重复");
            }
            requireText(recordType, "name", 100, "履历类型名称", errors);
            List<JsonNode> nestedFields = elements(recordType.get("fields"), "履历字段", errors, true);
            validateFields(nestedFields, Set.of(), true, "recordTypes." + code, errors);
        }
        validatePrintLayout(
                definition.get("printLayout"), groupCodes, subtableCodes, recordCodes, errors);
        return List.copyOf(errors);
    }

    private void validateFields(
            List<JsonNode> fields,
            Set<String> groupCodes,
            boolean nested,
            String prefix,
            List<String> errors) {
        Set<String> codes = new HashSet<>();
        for (JsonNode field : fields) {
            String code = text(field, "code");
            if (!fieldCode(code) || !codes.add(code)) {
                errors.add(prefix + " 字段编码为空、格式无效或重复");
            }
            requireText(field, "name", 150, prefix + " 字段名称", errors);
            String type = text(field, "type");
            if (!TYPES.contains(type)) {
                errors.add(prefix + "." + code + " 字段类型无效");
                continue;
            }
            if (!nested && field.has("group")) {
                String group = text(field, "group");
                if (group == null || !groupCodes.contains(group)) {
                    errors.add(prefix + "." + code + " 引用了不存在的分组");
                }
            }
            validateBoolean(field, "required", prefix + "." + code, errors);
            validateBoolean(field, "listable", prefix + "." + code, errors);
            validateBoolean(field, "searchable", prefix + "." + code, errors);
            validateBoolean(field, "importable", prefix + "." + code, errors);
            validateBoolean(field, "printable", prefix + "." + code, errors);
            validateBoolean(field, "mobileVisible", prefix + "." + code, errors);
            validateBoolean(field, "multiple", prefix + "." + code, errors);
            if (field.has("multiple")
                    && field.get("multiple").asBoolean()
                    && !ENUM_OR_DICT.contains(type)) {
                errors.add(prefix + "." + code + " 只有枚举和字典字段可以设置 multiple");
            }
            if (field.has("unit")) {
                String unit = text(field, "unit");
                if (!NUMERIC.contains(type)) {
                    errors.add(prefix + "." + code + " 只有数值字段可以设置单位");
                } else if (unit == null
                        || unit.length() > UNIT_CODE_MAX_LENGTH
                        || dictionaryApi.item("UNIT", unit).isEmpty()) {
                    errors.add(prefix + "." + code + " 单位编码不存在或已停用");
                }
            }
            validateNumericDefinition(field, type, prefix + "." + code, errors);
            validateChoiceDefinition(field, type, prefix + "." + code, errors);
            if (field.has("dictType") && !"DICT".equals(type)) {
                errors.add(prefix + "." + code + " 只有字典字段可以设置 dictType");
            }
            if (field.has("dictType") && "DICT".equals(type)) {
                String dictType = text(field, "dictType");
                if (dictType == null
                        || dictionaryApi.all().stream()
                                .map(DictionaryTypeView::code)
                                .noneMatch(dictType::equals)) {
                    errors.add(prefix + "." + code + " 字典类型不存在");
                }
            } else if ("DICT".equals(type)) {
                errors.add(prefix + "." + code + " 缺少 dictType");
            }
            if (field.has("paired")) {
                if (nested || !NUMERIC.contains(type)) {
                    errors.add(prefix + "." + code + " 该字段位置或类型不支持成对参数");
                }
                validatePaired(field.get("paired"), prefix + "." + code, errors);
            }
            JsonNode defaultValue = field.get("default");
            if (defaultValue != null && !defaultValue.isNull()) {
                List<FieldValidationError> valueErrors = new ArrayList<>();
                validateValue(defaultValue, field, prefix + "." + code, valueErrors);
                if (!valueErrors.isEmpty()) {
                    errors.add(prefix + "." + code + " 默认值不符合字段类型或取值范围");
                }
            }
        }
    }

    private void validateNumericDefinition(
            JsonNode field, String type, String path, List<String> errors) {
        JsonNode precision = field.get("precision");
        if (precision != null) {
            if (!NUMERIC.contains(type) || !precision.isIntegralNumber() || precision.asInt() < 0) {
                errors.add(path + " 的 precision 必须是非负整数且只用于数值字段");
            }
        }
        BigDecimal minimum = decimal(field.get("min"));
        BigDecimal maximum = decimal(field.get("max"));
        if (field.has("min") && minimum == null) {
            errors.add(path + " 的 min 必须是数值");
        }
        if (field.has("max") && maximum == null) {
            errors.add(path + " 的 max 必须是数值");
        }
        if ((field.has("min") || field.has("max")) && !NUMERIC.contains(type)) {
            errors.add(path + " 的范围只可用于数值字段");
        }
        if (minimum != null && maximum != null && minimum.compareTo(maximum) > 0) {
            errors.add(path + " 的 min 不能大于 max");
        }
    }

    private void validateChoiceDefinition(
            JsonNode field, String type, String path, List<String> errors) {
        if (!"ENUM".equals(type)) {
            if (field.has("options")) {
                errors.add(path + " 只有枚举字段可以设置 options");
            }
            return;
        }
        List<JsonNode> options = elements(field.get("options"), path + " options", errors, true);
        Set<String> codes = new HashSet<>();
        for (JsonNode option : options) {
            String code = text(option, "code");
            if (code == null || code.isBlank() || !codes.add(code)) {
                errors.add(path + " 的枚举编码为空或重复");
            }
            requireText(option, "name", 100, path + " 枚举名称", errors);
        }
    }

    private static void validatePaired(JsonNode paired, String path, List<String> errors) {
        List<JsonNode> sides =
                elements(
                        paired == null ? null : paired.get("sides"), path + " sides", errors, true);
        Set<String> codes = new HashSet<>();
        for (JsonNode side : sides) {
            String code = text(side, "code");
            if (!containerCode(code) || !codes.add(code)) {
                errors.add(path + " 的成对参数侧编码无效或重复");
            }
            requireText(side, "name", 100, path + " 成对参数侧名称", errors);
        }
    }

    private static void validatePrintLayout(
            JsonNode printLayout,
            Set<String> groups,
            Set<String> subtables,
            Set<String> recordTypes,
            List<String> errors) {
        if (printLayout == null || printLayout.isNull()) {
            return;
        }
        if (!printLayout.isObject()) {
            errors.add("printLayout 必须是 JSON 对象");
            return;
        }
        List<JsonNode> sections =
                elements(printLayout.get("sections"), "printLayout.sections", errors, false);
        for (JsonNode section : sections) {
            String type = text(section, "type");
            String ref = text(section, "ref");
            boolean valid =
                    switch (type == null ? "" : type) {
                        case "GROUP" -> ref != null && groups.contains(ref);
                        case "SUBTABLE" -> ref != null && subtables.contains(ref);
                        case "RECORDS" ->
                                "*".equals(ref) || (ref != null && recordTypes.contains(ref));
                        default -> false;
                    };
            if (!valid) {
                errors.add("printLayout.sections 引用了无效类型或编码");
            }
        }
    }

    List<FieldIndexEntry> fieldIndex(JsonNode definition) {
        List<FieldIndexEntry> entries = new ArrayList<>();
        addFields(
                entries,
                elements(definition.get("fields"), "fields", new ArrayList<>(), false),
                "",
                "FIELD",
                null);
        for (JsonNode subtable :
                elements(definition.get("subtables"), "subtables", new ArrayList<>(), false)) {
            String code = text(subtable, "code");
            String name = text(subtable, "name");
            addFields(
                    entries,
                    elements(subtable.get("fields"), "fields", new ArrayList<>(), false),
                    code + "[].",
                    "SUBTABLE",
                    name);
        }
        for (JsonNode recordType :
                elements(definition.get("recordTypes"), "recordTypes", new ArrayList<>(), false)) {
            String code = text(recordType, "code");
            String name = text(recordType, "name");
            addFields(
                    entries,
                    elements(recordType.get("fields"), "fields", new ArrayList<>(), false),
                    "records." + code + ".",
                    "RECORD",
                    name);
        }
        return List.copyOf(entries);
    }

    private static void addFields(
            List<FieldIndexEntry> entries,
            List<JsonNode> fields,
            String pathPrefix,
            String scope,
            String containerName) {
        for (JsonNode field : fields) {
            String code = text(field, "code");
            String name = text(field, "name");
            String label = containerName == null ? name : containerName + " / " + name;
            JsonNode paired = field.get("paired");
            if (paired != null && paired.isObject() && paired.path("sides").isArray()) {
                for (JsonNode side : paired.path("sides")) {
                    entries.add(
                            indexEntry(
                                    pathPrefix + code + "." + text(side, "code"),
                                    name + "（" + text(side, "name") + "）",
                                    field,
                                    scope));
                }
            } else {
                entries.add(indexEntry(pathPrefix + code, label, field, scope));
            }
        }
    }

    private static FieldIndexEntry indexEntry(
            String path, String label, JsonNode field, String scope) {
        return new FieldIndexEntry(
                path,
                label,
                text(field, "type"),
                text(field, "unit"),
                text(field, "dictType"),
                scope,
                bool(field, "searchable"),
                bool(field, "listable"),
                bool(field, "importable"));
    }

    ValidationResult validateValues(
            JsonNode definition,
            String scope,
            String scopeCode,
            JsonNode attrs,
            boolean forUpdate) {
        List<FieldValidationError> errors = new ArrayList<>();
        JsonNode fields = fieldsForScope(definition, scope, scopeCode);
        if (attrs == null || !attrs.isObject()) {
            errors.add(new FieldValidationError("$", "ATTR_TYPE", "属性值必须是对象"));
            return new ValidationResult(false, errors);
        }
        for (JsonNode field : fields) {
            String code = text(field, "code");
            JsonNode value = attrs.get(code);
            boolean present = value != null;
            if (!present) {
                if (!forUpdate && bool(field, "required")) {
                    errors.add(new FieldValidationError(code, "REQUIRED", "此字段为必填项"));
                }
                continue;
            }
            validateFieldValue(value, field, code, errors);
        }
        return new ValidationResult(errors.isEmpty(), errors);
    }

    private JsonNode fieldsForScope(JsonNode definition, String scope, String scopeCode) {
        if (!SCOPES.contains(scope)) {
            throw new IllegalArgumentException("属性作用域无效");
        }
        if ("FIELD".equals(scope)) {
            if (scopeCode != null) {
                throw new IllegalArgumentException("FIELD 作用域不能传 scopeCode");
            }
            JsonNode fields = definition.get("fields");
            return fields != null && fields.isArray() ? fields : objectMapper.createArrayNode();
        }
        String collection = "SUBTABLE".equals(scope) ? "subtables" : "recordTypes";
        JsonNode containers = definition.get(collection);
        if (containers != null && containers.isArray()) {
            for (JsonNode container : containers) {
                if (scopeCode != null && scopeCode.equals(text(container, "code"))) {
                    JsonNode fields = container.get("fields");
                    return fields != null && fields.isArray()
                            ? fields
                            : objectMapper.createArrayNode();
                }
            }
        }
        throw new IllegalArgumentException("属性作用域编码不存在");
    }

    JsonNode normalize(JsonNode definition, String scope, String scopeCode, JsonNode attrs) {
        JsonNode fields = fieldsForScope(definition, scope, scopeCode);
        ObjectNode normalized = objectMapper.createObjectNode();
        if (attrs == null || !attrs.isObject()) {
            return normalized;
        }
        for (JsonNode field : fields) {
            String code = text(field, "code");
            JsonNode value = attrs.get(code);
            if (value == null) {
                continue;
            }
            JsonNode paired = field.get("paired");
            if (paired != null && paired.isObject() && value.isObject()) {
                ObjectNode pairedValues = objectMapper.createObjectNode();
                for (JsonNode side : paired.path("sides")) {
                    String sideCode = text(side, "code");
                    JsonNode sideValue = value.get(sideCode);
                    if (sideValue != null) {
                        pairedValues.set(sideCode, sideValue.deepCopy());
                    }
                }
                normalized.set(code, pairedValues);
            } else {
                normalized.set(code, value.deepCopy());
            }
        }
        return normalized;
    }

    private void validateFieldValue(
            JsonNode value, JsonNode field, String path, List<FieldValidationError> errors) {
        boolean required = bool(field, "required");
        if (value == null || value.isNull() || value.isMissingNode()) {
            if (required) {
                errors.add(new FieldValidationError(path, "REQUIRED", "此字段为必填项"));
            }
            return;
        }
        JsonNode paired = field.get("paired");
        if (paired != null && paired.isObject()) {
            if (!value.isObject()) {
                errors.add(new FieldValidationError(path, "TYPE", "成对参数必须是对象"));
                return;
            }
            for (JsonNode side : paired.path("sides")) {
                String sideCode = text(side, "code");
                JsonNode sideValue = value.get(sideCode);
                if (sideValue == null) {
                    if (required) {
                        errors.add(
                                new FieldValidationError(
                                        path + "." + sideCode, "REQUIRED", "此字段为必填项"));
                    }
                } else {
                    validateValue(sideValue, field, path + "." + sideCode, errors);
                }
            }
            return;
        }
        if (bool(field, "multiple")) {
            if (!value.isArray()) {
                errors.add(new FieldValidationError(path, "TYPE", "此字段必须是数组"));
                return;
            }
            if (value.isEmpty() && required) {
                errors.add(new FieldValidationError(path, "REQUIRED", "此字段为必填项"));
                return;
            }
            int index = 0;
            for (JsonNode item : value) {
                validateValue(item, field, path + "[" + index + "]", errors);
                index++;
            }
            return;
        }
        if (required && value.isTextual() && value.asString().isBlank()) {
            errors.add(new FieldValidationError(path, "REQUIRED", "此字段为必填项"));
            return;
        }
        validateValue(value, field, path, errors);
    }

    private void validateValue(
            JsonNode value, JsonNode field, String path, List<FieldValidationError> errors) {
        if (value == null || value.isNull()) {
            if (bool(field, "required")) {
                errors.add(new FieldValidationError(path, "REQUIRED", "此字段为必填项"));
            }
            return;
        }
        String type = text(field, "type");
        boolean valid =
                switch (type == null ? "" : type) {
                    case "TEXT", "TEXTAREA" -> value.isTextual();
                    case "NUMBER" -> value.isNumber() && numberValid(value, field, false);
                    case "INTEGER" -> value.isIntegralNumber() && numberValid(value, field, true);
                    case "DATE" -> dateValid(value);
                    case "DATETIME" -> dateTimeValid(value);
                    case "BOOLEAN" -> value.isBoolean();
                    case "ENUM" -> enumValid(value, field);
                    case "DICT" -> dictionaryValid(value, field);
                    case "REF_EQUIPMENT", "REF_LOCATION", "REF_ORG", "REF_PERSON" ->
                            uuidValid(value);
                    case "FILE" -> fileIdsValid(value);
                    default -> false;
                };
        if (!valid) {
            String code =
                    "NUMBER".equals(type) || "INTEGER".equals(type)
                            ? "RANGE_OR_PRECISION"
                            : "TYPE_OR_VALUE";
            errors.add(new FieldValidationError(path, code, "字段值不符合声明的类型、精度或取值范围"));
        }
    }

    private static boolean numberValid(JsonNode value, JsonNode field, boolean integer) {
        BigDecimal number = decimal(value);
        if (number == null) {
            return false;
        }
        if (integer && number.stripTrailingZeros().scale() > 0) {
            return false;
        }
        JsonNode precision = field.get("precision");
        if (precision != null
                && !precision.isNull()
                && number.stripTrailingZeros().scale() > precision.asInt()) {
            return false;
        }
        BigDecimal minimum = decimal(field.get("min"));
        BigDecimal maximum = decimal(field.get("max"));
        return (minimum == null || number.compareTo(minimum) >= 0)
                && (maximum == null || number.compareTo(maximum) <= 0);
    }

    private boolean enumValid(JsonNode value, JsonNode field) {
        if (!value.isTextual()) {
            return false;
        }
        JsonNode options = field.get("options");
        if (options == null || !options.isArray()) {
            return false;
        }
        for (JsonNode option : options) {
            if (value.asString().equals(text(option, "code"))) {
                return true;
            }
        }
        return false;
    }

    private boolean dictionaryValid(JsonNode value, JsonNode field) {
        return value.isTextual()
                && text(field, "dictType") != null
                && dictionaryApi.item(text(field, "dictType"), value.asString()).isPresent();
    }

    private static boolean uuidValid(JsonNode value) {
        if (!value.isTextual()) {
            return false;
        }
        try {
            UUID.fromString(value.asString());
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean fileIdsValid(JsonNode value) {
        if (!value.isArray()) {
            return false;
        }
        for (JsonNode item : value) {
            if (!uuidValid(item)) {
                return false;
            }
        }
        return true;
    }

    private static boolean dateValid(JsonNode value) {
        if (!value.isTextual()) {
            return false;
        }
        try {
            LocalDate.parse(value.asString());
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static boolean dateTimeValid(JsonNode value) {
        if (!value.isTextual()) {
            return false;
        }
        try {
            OffsetDateTime.parse(value.asString());
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static void validateBoolean(
            JsonNode definition, String key, String path, List<String> errors) {
        if (definition.has(key) && !definition.get(key).isBoolean()) {
            errors.add(path + "." + key + " 必须是布尔值");
        }
    }

    private static void requireText(
            JsonNode node, String key, int maxLength, String label, List<String> errors) {
        String value = text(node, key);
        if (value == null || value.isBlank() || value.length() > maxLength) {
            errors.add(label + "不能为空且长度不能超过 " + maxLength + " 个字符");
        }
    }

    private static List<JsonNode> elements(
            JsonNode array, String label, List<String> errors, boolean required) {
        if (array == null) {
            if (required) {
                errors.add(label + " 必须是数组");
            }
            return List.of();
        }
        if (!array.isArray()) {
            errors.add(label + " 必须是数组");
            return List.of();
        }
        List<JsonNode> values = new ArrayList<>();
        array.forEach(values::add);
        return values;
    }

    private static BigDecimal decimal(JsonNode node) {
        if (node == null || !node.isNumber()) {
            return null;
        }
        return node.decimalValue();
    }

    private static boolean fieldCode(String code) {
        return code != null && FIELD_CODE.matcher(code).matches();
    }

    private static boolean containerCode(String code) {
        return code != null && CONTAINER_CODE.matcher(code).matches();
    }

    private static String text(JsonNode node, String key) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(key);
        return value != null && value.isTextual() ? value.asString() : null;
    }

    private static boolean bool(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        return value != null && value.isBoolean() && value.asBoolean();
    }
}
