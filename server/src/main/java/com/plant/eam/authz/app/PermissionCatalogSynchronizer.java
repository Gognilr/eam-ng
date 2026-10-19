package com.plant.eam.authz.app;

import com.plant.eam.authz.api.MenuCatalog;
import com.plant.eam.authz.api.MenuDefinition;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.PermissionCatalog;
import com.plant.eam.authz.api.PermissionDef;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleMenuDef;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class PermissionCatalogSynchronizer implements ApplicationRunner {

    private final PermissionApi permissionApi;
    private final List<PermissionCatalog> catalogs;
    private final List<MenuCatalog> menuCatalogs;
    private final List<EamModule> modules;

    PermissionCatalogSynchronizer(
            PermissionApi permissionApi,
            List<PermissionCatalog> catalogs,
            List<MenuCatalog> menuCatalogs,
            List<EamModule> modules) {
        this.permissionApi = permissionApi;
        this.catalogs = catalogs;
        this.menuCatalogs = menuCatalogs;
        this.modules = modules;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<PermissionDef> legacyPermissions =
                catalogs.stream().flatMap(catalog -> catalog.permissions().stream()).toList();
        List<PermissionDef> modulePermissions =
                modules.stream()
                        .flatMap(module -> module.permissions().stream())
                        .map(
                                permission ->
                                        new PermissionDef(
                                                permission.code(),
                                                permission.moduleCode(),
                                                permission.name(),
                                                permission.type(),
                                                permission.parentCode(),
                                                permission.sort()))
                        .toList();
        List<PermissionDef> permissions =
                Stream.concat(legacyPermissions.stream(), modulePermissions.stream()).toList();
        permissionApi.register(permissions);
        List<ModuleMenuDef> catalogMenus =
                menuCatalogs.stream()
                        .flatMap(catalog -> catalog.menus().stream())
                        .map(PermissionCatalogSynchronizer::toModuleMenuDef)
                        .toList();
        permissionApi.registerMenus(
                Stream.concat(
                                modules.stream().flatMap(module -> module.menus().stream()),
                                catalogMenus.stream())
                        .toList());
    }

    private static ModuleMenuDef toModuleMenuDef(MenuDefinition menu) {
        return new ModuleMenuDef(
                menu.code(),
                menu.moduleCode(),
                menu.parentCode(),
                menu.name(),
                menu.routePath(),
                menu.icon(),
                menu.permissionCode(),
                menu.sort());
    }
}
