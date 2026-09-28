package com.plant.eam.authz.api;

import com.plant.eam.common.security.ScopeFilter;
import java.util.UUID;

public interface UserScopeApi {
    ScopeFilter scopeOf(UUID userId, String docType, boolean writeAccess);
}
