package com.plant.eam.authz.app;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.authz.api.PermissionCatalog;
import com.plant.eam.authz.api.PermissionDef;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class PermissionCatalogSynchronizer implements ApplicationRunner {

    private final PermissionApi permissionApi;
    private final List<PermissionCatalog> catalogs;

    PermissionCatalogSynchronizer(PermissionApi permissionApi, List<PermissionCatalog> catalogs) {
        this.permissionApi = permissionApi;
        this.catalogs = catalogs;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<PermissionDef> permissions =
                catalogs.stream().flatMap(catalog -> catalog.permissions().stream()).toList();
        permissionApi.register(permissions);
    }
}
