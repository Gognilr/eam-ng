package com.plant.eam.authz.api;

import java.util.Collection;

/** 模块提供自身声明的权限点，由 authz 启动时同步。 */
public interface PermissionCatalog {
    Collection<PermissionDef> permissions();
}
