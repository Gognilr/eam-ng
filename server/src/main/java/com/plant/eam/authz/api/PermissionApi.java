package com.plant.eam.authz.api;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface PermissionApi {
    boolean has(UUID userId, String permissionCode);

    List<String> authorities(UUID userId);

    void register(Collection<PermissionDef> permissions);
}
