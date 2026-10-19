package com.plant.eam.common.module;

import java.util.List;

/** 模块声明的字典类型及其代码依赖内置项。 */
public record ModuleDictionaryTypeDef(
        String code,
        String name,
        boolean hierarchical,
        boolean itemsEditable,
        String description,
        List<ModuleDictionaryItemDef> builtinItems) {

    public ModuleDictionaryTypeDef {
        builtinItems = List.copyOf(builtinItems);
    }
}
