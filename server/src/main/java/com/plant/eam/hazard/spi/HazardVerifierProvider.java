package com.plant.eam.hazard.spi;

import java.util.*;

/** Q-110 未裁定前无默认实现，禁止从客户端指定核实人或推算岗位。 */
public interface HazardVerifierProvider {
    record Assignment(UUID ruleVersion, Set<UUID> userIds) {}

    Optional<Assignment> resolve(String source, String suggestedLevel, String category, UUID owner);
}
