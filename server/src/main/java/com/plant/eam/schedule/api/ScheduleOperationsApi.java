package com.plant.eam.schedule.api;

import java.util.*;

public interface ScheduleOperationsApi {
    List<Job> jobs();

    UUID requestRun(String code);

    /** Stops acquiring scheduled jobs while preserving all persisted task instances. */
    void pauseForMaintenance();

    /** Resumes persisted jobs after the maintenance gate has been verified and reopened. */
    void resumeAfterMaintenance();

    @io.swagger.v3.oas.annotations.media.Schema(name = "ScheduledJobSummary")
    record Job(
            String code,
            String ownerModule,
            boolean enabled,
            boolean oneTime,
            List<ScheduleJobView> recentExecutions,
            List<String> availableActions) {}
}
