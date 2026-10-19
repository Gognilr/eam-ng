package com.plant.eam.common.imports;

/** A column in a module-owned import definition. */
public record ImportColumn(
        String code,
        String name,
        ImportValueType type,
        boolean required,
        String unit,
        String dictionaryCode,
        String description) {}
