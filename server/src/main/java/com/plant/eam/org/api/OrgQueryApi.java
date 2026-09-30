package com.plant.eam.org.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 组织与人员的只读查询接口。 */
public interface OrgQueryApi {
    OrgUnitRef unit(UUID id);

    java.util.Optional<OrgUnitRef> unitByCode(String code);

    boolean isUnder(UUID unitId, UUID ancestorId);

    boolean hasTag(UUID unitId, String tagCode);

    boolean hasType(UUID unitId, String typeCode);

    boolean hasDuty(UUID personId, String dutyCode);

    java.util.Optional<OrgUnitRef> nearestWithType(UUID unitId, String typeCode);

    List<PersonRef> personsWithDuty(UUID unitId, String dutyCode);

    List<PersonRef> specialtyEngineers(String specialtyCode, UUID deptTagOrgId);

    List<OrgUnitRef> unitsWithTag(String tagCode);

    Optional<UUID> supervisorPost(UUID unitId);

    List<PersonRef> personsWithMinDutyRank(UUID unitId, int minDutyRank);

    List<PersonRef> personsWithPost(UUID postId);

    PersonRef person(UUID personId);

    java.util.Optional<PersonSyncRef> personForSync(UUID personId);

    /** Active people within the active organization subtree, ordered by person id. */
    List<PersonSyncRef> activePersonsInTree(UUID rootUnitId);

    List<UUID> currentPostIds(UUID personId);

    List<UUID> currentPostOrgUnitIds(UUID personId);

    boolean activePost(UUID postId);

    List<String> specialtyCodes(UUID personId);

    Optional<String> unitPath(UUID unitId);

    List<UUID> unitsInTree(UUID rootId);
}
