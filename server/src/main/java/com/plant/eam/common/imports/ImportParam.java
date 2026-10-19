package com.plant.eam.common.imports;

/** A value selected before an import template is generated. */
public record ImportParam(
        String code,
        String name,
        ImportValueType type,
        boolean required,
        String dictionaryCode,
        String description) {}
