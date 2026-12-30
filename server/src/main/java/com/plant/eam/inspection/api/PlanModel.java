package com.plant.eam.inspection.api;

import static com.plant.eam.inspection.api.InspectionModel.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;

/** 计划写入只接受目标键、版本、分派和排程；任务原件和撤回标志均由服务端生成。 */
public final class PlanModel {
    private PlanModel() {}

    public enum PlanTarget {
        ROUTE,
        OBJ_GROUP,
        SWITCH
    }

    public enum FrequencyKind {
        EVERY_N_HOURS,
        TIMES_OF_DAY,
        PER_SHIFT,
        DAILY,
        WEEKLY,
        MONTHLY,
        EVENT
    }

    public enum UnitEvent {
        AFTER_START,
        BEFORE_STOP
    }

    public enum PendingChoice {
        KEEP,
        REGENERATE
    }

    public enum InspectionTaskState {
        PENDING,
        IN_PROGRESS,
        COMPLETED,
        COMPLETED_LATE,
        MISSED,
        CANCELLED
    }

    public record Frequency(
            @NotNull FrequencyKind kind,
            String anchor,
            @Positive Integer hours,
            List<@NotBlank String> times,
            @Min(1) @Max(7) Integer dayOfWeek,
            @Min(1) @Max(31) Integer dayOfMonth,
            List<@NotNull @PositiveOrZero Integer> shiftOffsetsMinutes,
            UnitEvent event)
            implements Strict {}

    public record PlanDefinition(
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull PlanTarget targetKind,
            @NotNull UUID targetId,
            @NotNull @PositiveOrZero Integer targetVersion,
            @NotNull Layer layer,
            @NotNull UUID ownerOrgId,
            UUID unitId,
            UUID execOrgId,
            UUID execPostId,
            UUID execPostOrgId,
            @NotNull @Valid Frequency frequency,
            @NotNull @Positive Integer windowMinutes,
            @NotNull LocalDate validFrom,
            LocalDate validTo,
            UUID switchCheckpointId,
            @PositiveOrZero Integer switchCheckpointVersion,
            @NotNull Boolean nfcRequired,
            @NotNull Boolean enabled)
            implements Strict {}

    public record TargetChoice(
            UUID id, int version, String code, String name, Layer layer, UUID ownerOrgId) {}

    public record PlanWrite(
            @PositiveOrZero Integer version,
            PendingChoice pending,
            @NotNull @Valid PlanDefinition definition)
            implements Strict {}

    public record PlanAction(
            @NotNull @PositiveOrZero Integer version, @Size(max = 200) String reason)
            implements Strict {}

    public record PlanRevision(@NotNull UUID id, @NotNull @PositiveOrZero Integer version)
            implements Strict {}

    public record UnitPlanAction(
            @NotNull UUID unitId,
            @NotEmpty List<@NotNull @Valid PlanRevision> plans,
            @Size(max = 200) String reason)
            implements Strict {}

    public record InspectionShifts(List<String> starts) {}

    public record PlanView(
            UUID id,
            int version,
            PlanDefinition definition,
            String targetName,
            boolean paused,
            String pauseReason,
            boolean unitPaused,
            String unitPauseReason,
            int pendingCount,
            OffsetDateTime keepThrough,
            List<String> availableActions) {}

    public record TaskEquipment(
            EquipmentChoice machine,
            UUID locationId,
            UUID unitId,
            String specialtyCode,
            String domainCode,
            UUID installationId) {}

    public record TaskStop(
            int seq,
            UUID routePointId,
            UUID checkpointId,
            Integer checkpointVersion,
            String code,
            String name,
            UUID locationId,
            UUID ownerOrgId,
            Integer minSecFromPrev,
            List<TaskEquipment> equipment) {}

    public record TaskTarget(
            String code,
            String name,
            UUID teamOrgId,
            Integer minPointIntervalSec,
            List<TaskStop> stops) {}

    public record TaskChecks(UUID equipmentId, String skipReason, List<CheckItem> items) {}

    public record TaskSnapshot(
            PlanDefinition definition,
            TaskTarget target,
            List<TaskChecks> checks,
            CheckOptions options,
            List<String> shiftStarts) {}

    public record TaskSummary(
            UUID id,
            int version,
            long syncSeq,
            UUID planId,
            int planVersion,
            String planName,
            Layer layer,
            PlanTarget targetKind,
            UUID targetId,
            UUID ownerOrgId,
            UUID unitId,
            UUID execOrgId,
            UUID execPostId,
            UUID execPostOrgId,
            OffsetDateTime windowStart,
            OffsetDateTime windowEnd,
            InspectionTaskState status,
            OffsetDateTime startedAt,
            OffsetDateTime completedAt,
            UUID executorId,
            int pointTotal,
            int pointDone,
            int itemTotal,
            int itemDone,
            int abnormalCount,
            boolean suspicious,
            OffsetDateTime withdrawnAt,
            String withdrawReason,
            UUID eventId,
            ShiftWindow shift) {}

    public record ShiftWindow(String code, OffsetDateTime start, OffsetDateTime end) {}

    public record TaskPointView(
            UUID id,
            int version,
            int seq,
            UUID checkpointId,
            int checkpointVersion,
            String status,
            OffsetDateTime checkinAt,
            UUID personId,
            boolean tooFast) {}

    public record InspectionTaskView(
            TaskSummary task,
            TaskSnapshot snapshot,
            List<TaskPointView> points,
            List<String> availableActions) {}
}
