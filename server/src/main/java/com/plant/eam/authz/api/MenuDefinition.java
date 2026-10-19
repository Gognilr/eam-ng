package com.plant.eam.authz.api;

/** 模块菜单目录向 authz 提交的菜单定义。 */
public record MenuDefinition(
        String code,
        String moduleCode,
        String parentCode,
        String name,
        String routePath,
        String icon,
        String permissionCode,
        int sort) {}
