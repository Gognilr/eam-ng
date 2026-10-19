package com.plant.eam.rule.api;

import java.util.List;

/** SQL 谓词及其按出现顺序绑定的参数。 */
public record SqlFragment(String sql, List<Object> parameters) {

    public SqlFragment {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 条件不能为空");
        }
        parameters = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(parameters));
    }
}
