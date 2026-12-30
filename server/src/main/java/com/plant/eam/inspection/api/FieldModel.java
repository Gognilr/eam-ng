package com.plant.eam.inspection.api;

import static com.plant.eam.inspection.api.InspectionModel.*;

import com.plant.eam.inspection.api.AnomalyModel.AnomalyPhoto;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;

public final class FieldModel {
    private FieldModel() {}

    public record SpecialTemplateInput(
            @NotNull UUID ownerOrgId,
            @NotBlank @Size(max = 100) String name,
            @NotEmpty List<@NotBlank @Size(max = 300) String> items)
            implements Strict {}

    public record SpecialTemplate(
            UUID id,
            UUID ownerOrgId,
            String name,
            List<String> items,
            List<String> availableActions) {}

    public record SpecialIssue(
            @NotBlank String scopeKind,
            @NotNull UUID scopeId,
            @NotEmpty List<@NotNull UUID> organizations,
            @NotNull OffsetDateTime dueAt,
            UUID checkpointId,
            Integer checkpointVersion)
            implements Strict {}

    public record SpecialInput(
            @NotNull Integer version,
            @NotNull @Positive Integer seq,
            @NotBlank String result,
            @Size(max = 500) String note,
            String equipmentCode,
            @NotNull OffsetDateTime occurredAt,
            @Size(max = 32) String uid,
            @NotNull List<@NotNull @Valid AnomalyPhoto> photos,
            Severity severity)
            implements Strict {
        @Override
        public String toString() {
            return "专项检查记录";
        }
    }

    public record SpecialResult(
            UUID id,
            int seq,
            String result,
            String note,
            OffsetDateTime occurredAt,
            OffsetDateTime receivedAt,
            UUID personId,
            UUID equipmentId,
            UUID anomalyId,
            String anomalyStatus,
            List<UUID> photos) {}

    public record SpecialTask(
            UUID id,
            UUID checkId,
            int version,
            int checkVersion,
            String name,
            String scopeKind,
            UUID scopeId,
            UUID orgId,
            String orgName,
            OffsetDateTime dueAt,
            String checkpoint,
            List<String> items,
            List<SpecialResult> results,
            boolean closed,
            List<String> availableActions) {}

    public record CareMember(@NotNull UUID personId, @NotBlank String role) implements Strict {}

    public record CareTeamInput(
            @NotBlank String equipmentCode,
            @NotEmpty List<@NotNull @Valid CareMember> team,
            Integer version)
            implements Strict {}

    public record CareValue(
            @NotNull UUID itemId,
            @NotNull Integer version,
            String pointCode,
            @Size(max = 500) String value,
            @NotNull List<@NotNull @Valid AnomalyPhoto> photos)
            implements Strict {}

    public record CareInput(
            @NotNull Integer version,
            @NotNull Integer equipmentVersion,
            @NotNull Layer layer,
            @NotNull OffsetDateTime occurredAt,
            @NotEmpty List<@NotNull @Valid CareValue> values)
            implements Strict {}

    public record CareObservation(
            CheckItem original, CareValue reading, ResultLevel level, UUID anomalyId) {}

    public record CareBatch(
            UUID id,
            Layer layer,
            UUID personId,
            OffsetDateTime occurredAt,
            OffsetDateTime receivedAt,
            String source,
            List<CareObservation> readings) {}

    public record CareUnit(
            UUID id,
            int version,
            EquipmentChoice equipment,
            List<CareMember> team,
            List<CheckItem> items,
            CheckOptions options,
            List<CareBatch> history,
            List<String> availableActions) {}

    public record CareImportRow(int row, String refTag, String value, String error) {}

    public record InspectionDesk(
            List<String> availableActions,
            List<SpecialTemplate> templates,
            List<SpecialTask> tasks,
            List<CareUnit> units) {}

    public record FieldResult(UUID id) {}
}
