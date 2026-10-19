package com.plant.eam.authz.api;

public record PermissionDef(
        String code, String moduleCode, String name, String type, String parentCode, int sort) {
    public PermissionDef(String code, String moduleCode, String name, String type) {
        this(code, moduleCode, name, type, null, 0);
    }
}
