package com.plant.eam.authz.api;

import java.util.Optional;
import java.util.UUID;

/** 由单据模块提供对象的组织范围字段，避免 authz 跨模块读取业务表。 */
public interface DocScopeApi {
    String docType();

    Optional<UUID> ownerOrgId(UUID docId);
}
