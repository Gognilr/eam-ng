package com.plant.eam.config.api;

import java.util.Map;

public record DictionaryItemView(
        String code,
        String name,
        String parentCode,
        int sort,
        String color,
        Map<String, Object> extra,
        boolean builtin,
        boolean enabled,
        String remark,
        long syncSeq) {
    public DictionaryItemView {
        extra = extra == null ? Map.of() : Map.copyOf(extra);
    }
}
