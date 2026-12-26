package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.UUID;

/** Q-642 按原实物及左闭右开安装区间校验，调用者必须另行比对采集的安装编号。 */
public interface EquipmentOccurrenceApi {
    record Match(
            UUID equipmentId,
            UUID locationId,
            UUID installationId,
            String code,
            String tagNo,
            UUID ownerOrgId,
            String specialtyCode,
            String domainCode,
            String useStatus) {}

    java.util.Optional<Match> find(UUID equipmentId, UUID locationId, OffsetDateTime at);

    Match require(UUID equipmentId, UUID locationId, OffsetDateTime at);
}
