package com.plant.eam.project.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

/** 授权的现场责任系统按原项目版、交底、机具、隔离和人员逐一核实。无提供方时不签批。 */
public interface StartupEvidence {
    Optional<UUID> clearance(UUID project,int version,String action,UUID item);
    boolean valid(UUID project,UUID evidence,String action,UUID item);
}
