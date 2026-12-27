package com.plant.eam.asset.spi;

import com.plant.eam.asset.api.RunEventCmd;
import com.plant.eam.asset.api.RunEventSource;
import java.util.UUID;

/** 来源拥有方必须复核当前原单、已授权动作、操作者、实物和原始时间。不能仅复述传入字段。 */
public interface RunEventSourceProvider {
    RunEventSource source();

    boolean authorized(UUID actorId, RunEventCmd command);
}
