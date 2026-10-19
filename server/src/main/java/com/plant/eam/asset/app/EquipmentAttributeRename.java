package com.plant.eam.asset.app;

import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** P3 2.3：顶层字段改编码纯计算；不代表迁移范围、版本或授权已经核验。 */
public final class EquipmentAttributeRename {
    private static final Pattern FIELD_CODE = Pattern.compile("^[a-z][A-Za-z0-9]*$");

    private EquipmentAttributeRename() {}

    public static JsonNode apply(String from, String to, JsonNode original) {
        if (from == null
                || to == null
                || !FIELD_CODE.matcher(from).matches()
                || !FIELD_CODE.matcher(to).matches()
                || from.equals(to)) throw new IllegalArgumentException("迁移字段编码无效或源目标相同");
        if (original == null) return null;
        if (!original.isObject()) throw new IllegalArgumentException("待迁移属性必须为对象");
        if (original.has(from) && original.has(to))
            throw new IllegalArgumentException("来源与目标字段同时存在，不能覆盖目标值");
        ObjectNode result = (ObjectNode) original.deepCopy();
        if (result.has(from)) {
            JsonNode value = result.remove(from);
            result.set(to, value);
        }
        return result;
    }
}
