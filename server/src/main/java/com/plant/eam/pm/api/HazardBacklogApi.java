package com.plant.eam.pm.api;

import com.plant.eam.common.api.DomainEvent;
import java.util.UUID;

/** 以本轮隐患原件为来源，只有已保存的取消动作能够退回整改。 */
public interface HazardBacklogApi {
    record Cancelled(UUID hazard, UUID item, int version) implements DomainEvent {}

    UUID fromHazard(UUID hazard, int version, PmModel.Backlog command);

    boolean proven(Cancelled event);
}
