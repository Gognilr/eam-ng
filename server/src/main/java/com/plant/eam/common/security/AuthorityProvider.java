package com.plant.eam.common.security;

import java.util.UUID;

/** 提供用户当前有效的权限点；实现由 authz 模块提供。 */
public interface AuthorityProvider {
    AuthorizationSnapshot snapshot(UUID userId);
}
