package com.plant.eam.common.imports;

/** A validation failure attached to one import column. */
public record ImportFieldError(String columnKey, String message) {}
