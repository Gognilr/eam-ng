package com.plant.eam.rule.api;

import tools.jackson.databind.JsonNode;

/** 将条件编译为字段受白名单限制且值均可绑定的 SQL 条件。 */
public interface ConditionSqlCompiler {
    SqlFragment compile(JsonNode condition, FieldWhitelist fields);
}
