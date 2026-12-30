package com.plant.eam.hazard.spi;

import java.util.*;

/** 人员输出须由已确定的人员策略解析器核实。缺失或多提供方均不得按客户端自报办理。 */
public interface HazardRecipients {
    Set<UUID> resolve(UUID version, Object policy, UUID owner, UUID responsibleOrg);
}
