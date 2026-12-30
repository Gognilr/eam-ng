package com.plant.eam.inspection.api;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.common.api.DomainEvent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

public final class AnomalyModel {
    private AnomalyModel() {}

    public record AnomalyPhoto(
            @NotNull UUID fileId, @Pattern(regexp = "[a-fA-F0-9]{64}") String sha256)
            implements Strict {}

    public record AnomalyReport(
            UUID equipmentId,
            UUID locationId,
            UUID checkItemId,
            @PositiveOrZero Integer itemVersion,
            @Size(min = 1, max = 20) String pointCode,
            @NotNull Severity level,
            @Size(min = 1, max = 40) String phenomenonCode,
            @NotBlank String description,
            OffsetDateTime foundAt,
            List<@Valid @NotNull AnomalyPhoto> photos)
            implements Strict {
        public AnomalyReport {
            photos = photos == null ? List.of() : List.copyOf(photos);
        }
    }

    public record AnomalyHandling(
            @NotNull @PositiveOrZero Integer version,
            String comment,
            OffsetDateTime observeUntil,
            List<@Valid @NotNull AnomalyPhoto> photos)
            implements Strict {
        public AnomalyHandling {
            photos = photos == null ? List.of() : List.copyOf(photos);
        }
    }

    public record AnomalyReceipt(
            UUID id, int version, OffsetDateTime receivedAt, boolean replayed) {}

    public record AnomalyItem(UUID id, int version, String name, List<MeasuringPoint> points) {}

    public record AnomalyTarget(
            UUID equipmentId,
            UUID locationId,
            String code,
            String name,
            List<AnomalyItem> items,
            List<InspectionOption> phenomena) {}

    public record AnomalyThumbnail(String mimeType, String base64) {}

    public record AnomalySummary(
            UUID id,
            String docNo,
            int version,
            String status,
            Severity level,
            String source,
            UUID ownerOrgId,
            UUID unitId,
            UUID equipmentId,
            UUID locationId,
            String targetLabel,
            UUID checkItemId,
            String itemName,
            String pointCode,
            String phenomenonCode,
            String description,
            int occurrenceCount,
            OffsetDateTime firstFoundAt,
            OffsetDateTime lastFoundAt,
            OffsetDateTime latestReceivedAt,
            String latestValue,
            List<UUID> latestPhotoIds,
            OffsetDateTime handleDeadline,
            boolean escalated,
            OffsetDateTime observeUntil,
            boolean recheckDue,
            boolean dualBranch,
            List<String> availableActions) {}

    public record AnomalyPolicy(
            UUID versionId,
            List<UUID> matchedRows,
            boolean autoRepairDraft,
            Integer handleDeadlineMin,
            boolean requirePhoto,
            String defaultPriority) {}

    public record TrendEvidence(
            String reason, int riseCount, BigDecimal ratePct, List<UUID> recordIds) {}

    public record AnomalyOccurrence(
            UUID id,
            UUID recordId,
            UUID taskId,
            UUID opId,
            String channel,
            String source,
            OffsetDateTime foundAt,
            OffsetDateTime receivedAt,
            boolean timeSuspect,
            Severity level,
            ResultLevel originalLevel,
            String value,
            String unitCode,
            Integer itemVersion,
            String phenomenonCode,
            String description,
            List<UUID> photoIds,
            boolean photoMissing,
            UUID personId,
            AnomalyPolicy policy,
            TrendEvidence trend) {}

    public record AnomalyAction(
            int version,
            String action,
            String fromStatus,
            String toStatus,
            UUID personId,
            OffsetDateTime actedAt,
            OffsetDateTime receivedAt,
            boolean timeSuspect,
            String comment,
            OffsetDateTime observeUntil,
            List<UUID> photoIds,
            UUID occurrenceId) {}

    public record AnomalyBranch(
            UUID id,
            UUID occurrenceId,
            String targetType,
            String request,
            String stage,
            OffsetDateTime requestedAt,
            UUID targetId,
            String targetNo,
            OffsetDateTime linkedAt,
            OffsetDateTime stateAt,
            boolean active) {}

    public record AnomalyDetail(
            AnomalySummary anomaly,
            List<AnomalyOccurrence> occurrences,
            List<AnomalyAction> history,
            List<AnomalyBranch> branches,
            List<String> availableActions) {}

    public record AnomalyRaised(
            UUID anomalyId,
            UUID occurrenceId,
            UUID equipmentId,
            UUID checkItemId,
            String pointCode,
            Severity level,
            String source,
            OffsetDateTime foundAt)
            implements DomainEvent {
        public static final String TYPE = "inspection.anomaly.raised";
    }

    public record UrgentReported(
            UUID anomalyId,
            UUID occurrenceId,
            UUID equipmentId,
            UUID locationId,
            UUID ownerOrgId,
            String phenomenonCode,
            String description,
            List<UUID> photoIds,
            UUID personId,
            OffsetDateTime foundAt,
            OffsetDateTime receivedAt)
            implements DomainEvent {
        public static final String TYPE = "inspection.anomaly.urgent-reported";
    }

    public record AnomalyOverdue(UUID anomalyId, OffsetDateTime deadline, OffsetDateTime at)
            implements DomainEvent {
        public static final String TYPE = "inspection.anomaly.overdue";
    }
}
