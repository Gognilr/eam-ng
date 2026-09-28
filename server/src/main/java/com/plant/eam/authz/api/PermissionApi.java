package com.plant.eam.authz.api;

import com.plant.eam.common.module.ModuleMenuDef;
import com.plant.eam.iam.api.UserRef;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PermissionApi {
    boolean has(UUID userId, String permissionCode);

    List<String> authorities(UUID userId);

    List<UserRef> usersWithPermission(String permissionCode, UUID orgScopeOrNull);

    void register(Collection<PermissionDef> permissions);

    void registerMenus(Collection<ModuleMenuDef> menus);
}
