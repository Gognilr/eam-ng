package com.plant.eam.attr.api;

public record FieldIndexEntry(
        String fieldPath,
        String label,
        String dataType,
        String unitCode,
        String dictType,
        String scope,
        boolean searchable,
        boolean listable,
        boolean importable) {}
