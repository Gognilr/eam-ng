package com.plant.eam.pm.api;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public interface ProjectBacklogApi {
    record Pending(UUID id, int version, UUID equipment, String title, BigDecimal cost) {}

    Pending pending(UUID id, int version);

    boolean completed(UUID id, UUID project, UUID order);

    void release(UUID id, int version, UUID project);

    BigDecimal capacity(UUID executor);

    com.plant.eam.maint.api.MaintenanceOrderApi.Task procedure(
            UUID project, UUID backlog, UUID equipment, UUID source, String level);

    byte[] demand(UUID project, List<UUID> ids) throws java.io.IOException;
}
