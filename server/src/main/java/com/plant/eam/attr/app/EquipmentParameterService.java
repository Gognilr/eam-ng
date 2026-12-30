package com.plant.eam.attr.app;

import com.plant.eam.attr.api.EquipmentParameterApi;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.common.security.UserPrincipal;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.*;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;

@Service
@NoDataScope(reason = "Q-682：仅解释已核权设备原值，按原版本和设备分类约束自有模板，设备及引用 READ 由资产模块复核")
public class EquipmentParameterService
        implements EquipmentParameterApi, com.plant.eam.attr.api.EquipmentQualityApi {
    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Optional<JsonNode> originalFields(UUID classId, UUID versionId) {
        if (classId == null || versionId == null) return Optional.empty();
        return jdbc
                .queryForList(
                        """
                select (v.definition->'fields')::text from sys.attr_template_version v
                join sys.attr_template t on t.id=v.template_id
                where v.id=? and v.status in ('PUBLISHED','RETIRED')
                and t.target_kind='EQUIP_CLASS' and (t.target_ref=? or t.target_ref is null)
                """,
                        String.class,
                        versionId,
                        classId.toString())
                .stream()
                .filter(java.util.Objects::nonNull)
                .map(JSON::readTree)
                .filter(JsonNode::isArray)
                .findFirst();
    }

    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
                    .build();
    private final JdbcTemplate jdbc;

    public EquipmentParameterService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Optional<List<Field>> read(UUID classId, UUID versionId, String storedJson) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null
                || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof UserPrincipal actor)
                || actor.userId() == null)
            throw new BizException(CommonErrors.AUTHENTICATION_REQUIRED);
        if (classId == null || versionId == null) return Optional.empty();
        var definitions =
                jdbc.queryForList(
                        """
                select v.definition::text from sys.attr_template_version v
                join sys.attr_template t on t.id=v.template_id
                where v.id=? and v.status in ('PUBLISHED','RETIRED')
                  and t.target_kind='EQUIP_CLASS' and (t.target_ref=? or t.target_ref is null)
                """,
                        String.class,
                        versionId,
                        classId.toString());
        if (auth != SecurityContextHolder.getContext().getAuthentication())
            throw new BizException(CommonErrors.ACCESS_DENIED);
        if (definitions.size() != 1) return Optional.empty();
        try {
            var values = storedJson == null ? JSON.createObjectNode() : JSON.readTree(storedJson);
            return Optional.of(fields(JSON.readTree(definitions.getFirst()), values));
        } catch (JacksonException | IllegalArgumentException invalid) {
            // 旧定义有歧义时不能拼出一份看似完整的参数表，也不能回传原 JSON。
            return Optional.empty();
        }
    }

    private static List<Field> fields(JsonNode definition, JsonNode values) {
        require(values.isObject() && definition.path("fields").isArray());
        Map<String, String> groups = new HashMap<>();
        if (definition.has("groups")) {
            require(definition.get("groups").isArray());
            for (var group : definition.get("groups"))
                require(groups.put(text(group, "code"), text(group, "name")) == null);
        }
        var seen = new HashSet<String>();
        var result = new ArrayList<Field>();
        for (var field : definition.path("fields")) {
            String code = text(field, "code"),
                    name = text(field, "name"),
                    type = text(field, "type");
            require(seen.add(code));
            String group = field.has("group") ? groups.get(text(field, "group")) : null;
            require(!field.has("group") || group != null);
            String unit = field.has("unit") ? text(field, "unit") : null;
            boolean numeric = "NUMBER".equals(type) || "INTEGER".equals(type);
            require(unit == null || numeric);
            require(!field.has("multiple") || field.get("multiple").isBoolean());
            boolean multiple = field.path("multiple").asBoolean(false);
            require(!multiple || "ENUM".equals(type) || "DICT".equals(type));
            var value = values.path(code);
            if (field.has("paired")) {
                var sides = field.path("paired").path("sides");
                require(numeric && sides.isArray() && !sides.isEmpty());
                var keys = new HashSet<String>();
                for (var side : sides) {
                    var key = text(side, "code");
                    require(keys.add(key));
                    result.add(
                            item(
                                    group,
                                    name + "（" + text(side, "name") + "）",
                                    unit,
                                    type,
                                    false,
                                    value.path(key)));
                }
            } else result.add(item(group, name, unit, type, multiple, value));
        }
        return List.copyOf(result);
    }

    private static Field item(
            String group, String name, String unit, String type, boolean multiple, JsonNode value) {
        var texts = new ArrayList<String>();
        switch (type) {
            case "NUMBER", "INTEGER" -> {
                if (value.isIntegralNumber() || ("NUMBER".equals(type) && value.isBigDecimal()))
                    texts.add(value.decimalValue().toPlainString());
            }
            case "BOOLEAN" -> {
                if (value.isBoolean()) texts.add(Boolean.toString(value.booleanValue()));
            }
            case "TEXT", "TEXTAREA", "DATE", "DATETIME", "DICT", "ENUM" -> {
                if (multiple && value.isArray()) {
                    for (var entry : value) if (entry.isString()) texts.add(entry.asString());
                } else if (!multiple && value.isString()) texts.add(value.asString());
            }
            default -> {
                var reference = Reference.valueOf(type);
                var ids = new ArrayList<UUID>();
                if (reference == Reference.FILE) {
                    if (value.isArray()) for (var entry : value) addId(ids, entry);
                } else addId(ids, value);
                return new Field(group, name, null, List.of(), reference, ids);
            }
        }
        return new Field(group, name, unit, texts, null, List.of());
    }

    private static void addId(List<UUID> ids, JsonNode value) {
        if (!value.isString()) return;
        var raw = value.asString();
        try {
            var id = UUID.fromString(raw);
            if (id.toString().equalsIgnoreCase(raw)) ids.add(id);
        } catch (IllegalArgumentException invalid) {
            // 异常历史引用不按文本回显。
        }
    }

    private static String text(JsonNode node, String key) {
        var value = node.path(key);
        require(value.isString() && !value.asString().isBlank());
        return value.asString();
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("设备原参数定义不完整");
    }
}
