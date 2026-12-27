package com.plant.eam.asset.api;

import java.util.*;

/** 巡检引用。仅交互式入口可解析整组；调度只允许复核先前核准的精确引用。 */
public interface InspectionAssetApi {
    record Group(PositionGroupRef group, List<EquipmentRef> members) {}

    record Machine(
            UUID id,
            UUID owner,
            UUID location,
            UUID unit,
            UUID classification,
            String domain,
            String specialty,
            String code,
            String name,
            String tag) {}

    record Use(String state, int version) {}

    Group lockVisibleGroup(UUID id);

    boolean groupAt(UUID id, UUID unit);

    boolean lockGroup(UUID id, int version, UUID unit, List<UUID> members);

    boolean lockLocation(UUID id, UUID owner, boolean unit);

    Optional<Use> lockUse(Machine reference);
}
