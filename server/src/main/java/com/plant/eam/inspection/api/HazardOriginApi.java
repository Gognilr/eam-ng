package com.plant.eam.inspection.api;

import com.plant.eam.inspection.api.AnomalyModel.UrgentReported;
import java.time.OffsetDateTime;
import java.util.*;

public interface HazardOriginApi {
    record Origin(
            UUID branch,
            UUID anomaly,
            UUID occurrence,
            UUID equipment,
            UUID location,
            UUID owner,
            UUID person,
            String description,
            String phenomenon,
            String criticality,
            List<UUID> photos,
            OffsetDateTime at,
            boolean urgent) {}

    boolean visible(UUID anomaly);

    Origin urgent(UrgentReported event);

    Origin transfer(UUID anomaly, int version);

    void progress(
            UUID branch,
            UUID occurrence,
            UUID hazard,
            String no,
            int version,
            String status,
            OffsetDateTime at);

    default void requireTerminal() {
        requireTerminal(null);
    }

    void requireTerminal(com.plant.eam.common.module.SyncExecutionContext context);
}
