package com.plant.eam.org.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 组织与人员的只读查询接口。 */
public interface OrgQueryApi {
    Optional<PersonRef> person(UUID personId);

    List<UUID> currentPostIds(UUID personId);

    List<UUID> currentPostOrgUnitIds(UUID personId);

    Optional<String> unitPath(UUID unitId);

    List<UUID> unitsInTree(UUID rootId);
}
