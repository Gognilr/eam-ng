package com.plant.eam.authz.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.PermissionCatalog;
import com.plant.eam.authz.api.PermissionDef;
import com.plant.eam.common.module.EamModule;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class PermissionCatalogSynchronizer implements ApplicationRunner {

    private final PermissionApi permissionApi;
    private final List<PermissionCatalog> catalogs;
    private final List<EamModule> modules;

    PermissionCatalogSynchronizer(
            PermissionApi permissionApi,
            List<PermissionCatalog> catalogs,
            List<EamModule> modules) {
        this.permissionApi = permissionApi;
        this.catalogs = catalogs;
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
        permissionApi.registerMenus(
                modules.stream().flatMap(module -> module.menus().stream()).toList());
    }
}
