package com.plant.eam.rule.api;

import com.plant.eam.common.module.RuleFactType;
import java.util.Objects;
import java.util.regex.Pattern;

/** 服务端登记的单个字段映射；拒绝非限定的 SQL 片段。 */
public record SqlField(RuleFactType type, String column) {

    private static final Pattern COLUMN =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    public SqlField {
        Objects.requireNonNull(type);
        Objects.requireNonNull(column);
        if (!COLUMN.matcher(column).matches()) {
            throw new IllegalArgumentException("SQL 字段必须是服务端白名单中的限定列名");
        }
    }
}
