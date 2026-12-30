package com.plant.eam.inspection.api;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.common.api.DomainEvent;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

public final class ExecutionModel {
    private ExecutionModel() {}

    public record InspectionReading(
            UUID id,
            OffsetDateTime recordAt,
            OffsetDateTime receivedAt,
            UUID taskId,
            UUID taskPointId,
            int seq,
            UUID equipmentId,
            UUID checkItemId,
            String itemCode,
            CheckType itemType,
            String pointCode,
            Layer layer,
            String equipState,
            BigDecimal valueNum,
            Integer valueInt,
            String valueText,
            String observeResult,
            String phenomenonCode,
            ResultLevel level,
            String leakKind,
            List<UUID> photoIds,
            UUID personId,
            UUID deviceId,
            UUID opId,
            UUID ownerOrgId,
            UUID unitId,
            boolean timeSuspect,
            boolean sameValueFlag,
            String source,
            Integer itemVersion,
            String unitCode) {}

    public record MeasureSeriesPoint(
            UUID recordId,
            OffsetDateTime recordAt,
            UUID taskId,
            UUID checkItemId,
            String pointCode,
            BigDecimal value,
            ResultLevel level,
            boolean timeSuspect,
            boolean sameValueFlag,
            Integer itemVersion,
            String unitCode,
            OffsetDateTime receivedAt) {}

    public record MissingItem(int seq, UUID equipmentId, UUID checkItemId, String pointCode) {}

    public record InspectionAssessment(
            UUID id,
            String kind,
            OffsetDateTime assessedAt,
            OffsetDateTime completedAt,
            String timing,
            boolean timeSuspect,
            List<Integer> missedPoints,
            List<MissingItem> missedItems,
            int nfcAbnormalCount,
            int itemTotal,
            int itemDone,
            boolean penaltyEnabled) {}

    public record InspectionAction(
            UUID opId,
            String action,
            int seq,
            UUID taskPointId,
            UUID personId,
            UUID deviceId,
            OffsetDateTime deviceTime,
            OffsetDateTime receivedAt,
            boolean timeSuspect,
            String timing,
            String reason,
            List<UUID> photoIds) {}

    public record MachineConfirmation(
            UUID opId,
            UUID equipmentId,
            String beforeState,
            String equipState,
            int equipmentVersion,
            String runEvent,
            int expected) {}

    public record ExecutionHistory(
            UUID taskId,
            int version,
            List<InspectionAction> actions,
            List<MachineConfirmation> machines,
            List<InspectionAssessment> assessments,
            boolean timeSuspect,
            int nfcAbnormalCount,
            List<String> availableActions) {}

    public record InspectionStatistics(
            long scheduled,
            long completed,
            long completedOnTime,
            long completedLate,
            long originallyMissed,
            long missedPoints,
            long missedItems,
            long abnormalTags,
            long suspectTimes,
            long delayedUploads) {}

    public record InspectionPenalty(
            UUID id,
            UUID taskId,
            UUID assessmentId,
            String missedKind,
            String missedKey,
            String targetKind,
            UUID teamOrgId,
            UUID personId,
            BigDecimal points,
            String period,
            UUID ruleVersionId,
            boolean voided,
            String voidReason) {}

    public record LastReading(
            UUID checkItemId,
            String pointCode,
            BigDecimal valueNum,
            Integer valueInt,
            OffsetDateTime recordAt) {}

    public record FieldMachine(
            EquipmentChoice equipment,
            String skipReason,
            List<CheckItem> items,
            List<LastReading> lastValues) {}

    public record FieldStop(
            int seq,
            UUID taskPointId,
            UUID checkpointId,
            String name,
            boolean submitted,
            List<FieldMachine> machines,
            List<String> availableActions) {}

    public record FieldTask(
            UUID taskId,
            int planVersion,
            int version,
            String status,
            OffsetDateTime windowStart,
            OffsetDateTime windowEnd,
            boolean nfcRequired,
            CheckOptions options,
            List<FieldStop> stops,
            List<String> availableActions) {}

    /** 只发布已保存的来源键。后续处理据此重读原件，不把发现等同于办结。 */
    public record RecordFound(
            UUID recordId,
            OffsetDateTime recordAt,
            UUID taskId,
            UUID opId,
            UUID equipmentId,
            UUID checkItemId,
            String pointCode,
            ResultLevel level)
            implements DomainEvent {
        public static final String TYPE = "inspection.record.found";
    }

    public record TaskMissed(UUID assessmentId, UUID taskId, OffsetDateTime assessedAt)
            implements DomainEvent {
        public static final String TYPE = "inspection.task.missed";
    }

    public record TagAbnormal(UUID opId, UUID taskId, UUID checkpointId, OffsetDateTime deviceTime)
            implements DomainEvent {
        public static final String TYPE = "inspection.nfc.abnormal";
    }
}
