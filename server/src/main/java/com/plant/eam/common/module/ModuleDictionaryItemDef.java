package com.plant.eam.common.module;

import java.util.Map;

/** 模块声明的代码依赖内置字典项。 */
public record ModuleDictionaryItemDef(
        String code,
        String name,
        String parentCode,
        int sort,
        String color,
        Map<String, Object> extra,
        String remark) {

    public ModuleDictionaryItemDef {
        extra = extra == null ? Map.of() : Map.copyOf(extra);
    }
}
