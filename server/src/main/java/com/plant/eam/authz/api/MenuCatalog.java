package com.plant.eam.authz.api;

import java.util.Collection;

/** 模块声明的菜单项，由 authz 启动时同步。 */
public interface MenuCatalog {
    Collection<MenuDefinition> menus();
}
