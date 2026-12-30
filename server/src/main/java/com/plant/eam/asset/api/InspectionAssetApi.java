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

    UUID lockInstallation(UUID equipment, UUID location);

    /** 只供交互式切换窗口判断是否有可办动作。异常时间线只撤下该实物动作。 */
    boolean switchReady(UUID equipment, boolean outgoing);

    Optional<Use> lockUse(Machine reference);

    /** 供巡检按已有实物核对唯一当前安装，历史时刻须在该区间内。 */
    record Placement(Machine machine, UUID installation, java.time.Instant since) {}

    default Optional<Placement> placement(UUID equipment) {
        return Optional.empty();
    }
}
