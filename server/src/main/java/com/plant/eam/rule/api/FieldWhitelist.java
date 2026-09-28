package com.plant.eam.rule.api;

import java.util.Map;
import java.util.Objects;

/** 为一次查询构造的服务端事实键白名单。 */
public record FieldWhitelist(Map<String, SqlField> fields) {

    public FieldWhitelist {
        fields = Map.copyOf(fields);
        fields.forEach(
                (key, value) -> {
                    if (key == null || key.isBlank() || Objects.isNull(value)) {
                        throw new IllegalArgumentException("SQL 字段白名单无效");
                    }
                });
    }

    public SqlField require(String factKey) {
        SqlField field = fields.get(factKey);
        if (field == null) {
            throw new IllegalArgumentException("事实不在查询字段白名单中");
        }
        return field;
    }
}
