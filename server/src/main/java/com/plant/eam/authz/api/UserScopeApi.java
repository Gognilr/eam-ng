package com.plant.eam.authz.api;

import com.plant.eam.common.security.ScopeFilter;
import java.util.UUID;

public interface UserScopeApi {
    /** 仅供按接收人筛选投递目标，沿用对象范围与参与权，默认拒绝。 */
    default boolean canReadForDelivery(UUID userId, String docType, UUID docId) {
        return false;
    }

    ScopeFilter scopeOf(UUID userId, String docType, boolean writeAccess);
}
