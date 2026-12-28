package com.plant.eam.authz.api;

import java.util.UUID;

public interface RoleMembershipApi {
    boolean holds(UUID userId, UUID roleId);
}
