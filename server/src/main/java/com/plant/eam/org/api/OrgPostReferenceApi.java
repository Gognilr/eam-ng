package com.plant.eam.org.api;

import java.util.UUID;

/** 已核组织范围内的岗位引用；不枚举人员或岗位资料。 */
public interface OrgPostReferenceApi {
    boolean belongsTo(UUID postId, UUID organizationId);

    boolean lockActive(UUID postId, UUID organizationId);
}
