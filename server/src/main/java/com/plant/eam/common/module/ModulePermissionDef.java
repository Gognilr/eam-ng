package com.plant.eam.common.module;

/** Permission metadata declared by a module. */
public record ModulePermissionDef(
        String code, String moduleCode, String name, String type, String parentCode, int sort) {}
