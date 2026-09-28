package com.plant.eam.common.module;

/** Menu metadata declared by a module. */
public record ModuleMenuDef(
        String code,
        String moduleCode,
        String parentCode,
        String name,
        String routePath,
        String icon,
        String permissionCode,
        int sort) {}
