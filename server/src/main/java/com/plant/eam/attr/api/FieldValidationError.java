package com.plant.eam.attr.api;

public record FieldValidationError(String fieldPath, String code, String message) {}
