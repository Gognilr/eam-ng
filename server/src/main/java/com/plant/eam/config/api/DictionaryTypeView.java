package com.plant.eam.config.api;

import java.util.List;

public record DictionaryTypeView(
        String code,
        String name,
        String moduleCode,
        boolean hierarchical,
        boolean itemsEditable,
        List<DictionaryItemView> items) {
    public DictionaryTypeView {
        items = List.copyOf(items);
    }
}
