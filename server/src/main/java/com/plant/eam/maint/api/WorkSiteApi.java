package com.plant.eam.maint.api;

import java.time.*;
import java.util.*;

/** 工单原设备与变更轮次。未勾选项目不构成免办依据。 */
public interface WorkSiteApi {
    record WorkSite(
            UUID order,
            UUID equipment,
            UUID location,
            UUID installation,
            UUID owner,
            int version,
            String status,
            UUID executor,
            Set<String> required,
            Instant interrupted,
            Instant rework) {}

    WorkSite lock(UUID order);
}
