package com.plant.eam.maint.api;

import java.time.OffsetDateTime;
import java.util.*;

public interface WorkOrderApi {
    record Request(UUID anomalyId, UUID branchId, UUID occurrenceId) {}

    record Source(
            Request request,
            UUID equipment,
            UUID location,
            UUID owner,
            UUID unit,
            String specialty,
            String domain,
            UUID reporter,
            OffsetDateTime occurred,
            OffsetDateTime received,
            String phenomenon,
            String description,
            String reading,
            String measureUnit,
            UUID recordId,
            UUID taskId,
            List<UUID> photos,
            UUID policyVersion,
            String priority,
            boolean emergency) {}

    record Result(UUID id, String docNo, int version, String status) {}

    UUID createDraftFromSource(Request request);

    Result createAndSubmit(Request request);

    Optional<Result> visible(UUID id);

    boolean proven(WorkOrderProgress progress);
}
