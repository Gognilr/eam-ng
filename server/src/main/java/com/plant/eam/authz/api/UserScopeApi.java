package com.plant.eam.authz.api;

import java.util.UUID;

public interface UserScopeApi {
    ScopeFilter scopeOf(UUID userId, String docType, boolean writeAccess);
}
