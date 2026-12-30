package com.plant.eam.hazard.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.OffsetDateTime;
import java.util.*;

public final class HazardModel {
    private HazardModel() {}

    public interface Strict {
        @JsonAnySetter
        default void unknown(String name, Object value) {
            throw new IllegalArgumentException("不支持的初报字段");
        }
    }

    public record HazardPhoto(
            @NotNull UUID fileId, @Pattern(regexp = "[a-fA-F0-9]{64}") String sha256)
            implements Strict {}

    public record HazardReport(
            String code,
            boolean location,
            @Size(max = 2000) String description,
            String categoryCode,
            String suggestedLevel,
            OffsetDateTime foundAt,
            UUID anomalyId,
            Integer anomalyVersion,
            @NotNull List<@NotNull @Valid HazardPhoto> photos,
            boolean draft)
            implements Strict {}

    public record HazardDecision(
            @NotNull Integer version,
            String reason,
            String categoryCode,
            String levelCode,
            UUID respOrgId,
            UUID respPersonId,
            OffsetDateTime dueAt,
            @Size(max = 1000) String measures,
            Boolean temporary,
            UUID duplicateOf,
            @NotNull List<@NotNull @Valid HazardPhoto> photos,
            List<PreventionModel.@NotNull @Valid Participant> participants)
            implements Strict {}

    public record HazardView(
            UUID id,
            String no,
            int version,
            String status,
            String source,
            UUID ownerOrgId,
            UUID equipmentId,
            UUID locationId,
            UUID reporterId,
            OffsetDateTime foundAt,
            OffsetDateTime receivedAt,
            String description,
            List<UUID> photoIds,
            UUID anomalyId,
            UUID occurrenceId,
            String categoryCode,
            String suggestedLevel,
            String levelCode,
            UUID respOrgId,
            UUID respPersonId,
            OffsetDateTime dueAt,
            String measures,
            Boolean temporary,
            String reason,
            UUID duplicateOf,
            List<String> availableActions) {}

    public record HazardChoice(String code, String name) {}

    public record HazardDesk(
            List<HazardView> reports,
            List<HazardChoice> categories,
            List<HazardChoice> levels,
            List<String> availableActions) {}

    public record HazardReceipt(UUID id, String no, String status, int version) {}
}
