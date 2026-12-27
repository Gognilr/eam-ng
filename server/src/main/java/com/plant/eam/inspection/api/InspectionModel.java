package com.plant.eam.inspection.api;

import com.fasterxml.jackson.annotation.JsonAnySetter;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/** B03 §3、§8。来源、定制标记、操作者和操作时刻仅由服务端确定。 */
public final class InspectionModel {
    private InspectionModel() {}

    public interface Strict {
        @JsonAnySetter
        default void unsupported(String field, Object value) {
            throw new IllegalArgumentException("巡检请求含未支持字段");
        }
    }

    public enum Layer {
        PATROL,
        SPOT,
        PRECISION,
        CARE,
        CARE_JOINT
    }

    public enum CheckType {
        OBSERVE,
        MEASURE,
        COUNT,
        TEXT,
        PHOTO
    }

    public enum UseState {
        RUNNING,
        STANDBY,
        UNDER_REPAIR,
        OUTSOURCED,
        IDLE,
        SEALED,
        PENDING_SCRAP,
        SCRAPPED
    }

    public enum Severity {
        WARN,
        ALARM,
        URGENT
    }

    public enum ResultLevel {
        NORMAL,
        WARN,
        ALARM,
        URGENT
    }

    public enum PhotoRule {
        ALWAYS,
        ON_ABNORMAL,
        NEVER
    }

    public enum LeakKind {
        DYNAMIC,
        STATIC
    }

    public enum Difference {
        MISSING,
        MANUAL,
        CUSTOMIZED,
        CHANGED,
        SAME,
        OTHER_CLASS
    }

    public record MeasuringPoint(
            @NotBlank @Size(max = 20) String code, @NotBlank @Size(max = 100) String name)
            implements Strict {}

    public record Phenomenon(@NotBlank @Size(max = 40) String code, Severity level)
            implements Strict {}

    public record CheckDefinition(
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull Layer layer,
            @NotNull CheckType itemType,
            @NotNull List<@NotNull @Valid MeasuringPoint> points,
            @Size(min = 1, max = 20) String unitCode,
            @Digits(integer = 12, fraction = 6) BigDecimal warnLow,
            @Digits(integer = 12, fraction = 6) BigDecimal warnHigh,
            @Digits(integer = 12, fraction = 6) BigDecimal alarmLow,
            @Digits(integer = 12, fraction = 6) BigDecimal alarmHigh,
            Severity countLevel,
            @NotNull List<@NotNull @Valid Phenomenon> phenomena,
            @NotEmpty List<@NotNull UseState> applicableStates,
            @Size(min = 1, max = 32) String methodCode,
            @Size(max = 100) String tool,
            @Size(max = 50) String refTag,
            @NotNull PhotoRule photoRule,
            LeakKind leakKind,
            @Positive Integer trendRiseCount,
            @Positive @Digits(integer = 4, fraction = 3) BigDecimal trendRatePct,
            @NotNull Integer sort,
            @NotNull Boolean enabled)
            implements Strict {}

    public record CheckWrite(@PositiveOrZero Integer version, @NotNull @Valid CheckDefinition item)
            implements Strict {}

    public record CheckItem(
            UUID id,
            int version,
            UUID parentId,
            UUID sourceStdItemId,
            Integer sourceVersion,
            boolean customized,
            CheckDefinition item) {}

    public record ItemDifference(
            CheckItem standard, CheckItem equipmentItem, Difference difference) {}

    public record ApplicableItems(
            EquipmentChoice equipment, Layer layer, String skipReason, List<CheckItem> items) {}

    public record ItemComparison(
            UUID equipmentId, UUID classId, String useStatus, List<ItemDifference> items) {}

    public record StandardSelection(
            @NotNull UUID classId, @NotNull UUID itemId, @NotNull @PositiveOrZero Integer version)
            implements Strict {}

    public record PropagateRequest(
            @NotNull UUID classId,
            @NotNull UUID itemId,
            @NotNull @PositiveOrZero Integer version,
            @NotNull UUID previewId)
            implements Strict {
        public StandardSelection selected() {
            return new StandardSelection(classId, itemId, version);
        }
    }

    public record AffectedEquipment(
            UUID equipmentId,
            String equipCode,
            String name,
            int equipmentVersion,
            UUID checkItemId,
            Integer version,
            Difference difference) {}

    public record PropagationPreview(
            UUID previewId, CheckItem standard, int affected, List<AffectedEquipment> equipment) {}

    public record PropagationResult(UUID previewId, int updated, OffsetDateTime appliedAt) {}

    public record InspectionOption(String code, String name, Severity defaultLevel) {}

    public record CheckOptions(
            List<InspectionOption> methods,
            List<InspectionOption> units,
            List<InspectionOption> phenomena) {}

    public record EquipmentChoice(
            UUID equipmentId,
            String equipCode,
            String name,
            String tagNo,
            UUID classId,
            UUID ownerOrgId,
            String useStatus,
            int version) {}

    public record CheckpointWrite(
            @PositiveOrZero Integer version,
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull UUID locationId,
            @NotNull Boolean enabled)
            implements Strict {}

    public record CheckpointView(
            UUID id,
            int version,
            String code,
            String name,
            UUID locationId,
            String locationName,
            UUID ownerOrgId,
            boolean enabled,
            boolean bound,
            OffsetDateTime boundAt,
            List<String> availableActions) {}

    public record BindTagRequest(
            @NotNull @PositiveOrZero Integer version,
            @NotNull UUID opId,
            @NotBlank @Pattern(regexp = "(?:[A-Fa-f0-9]{2}){1,16}") String uid)
            implements Strict {}

    public record TagBound(UUID checkpointId, UUID opId, int version, OffsetDateTime boundAt) {}

    public record RouteStop(
            @NotNull UUID checkpointId,
            @PositiveOrZero Integer minSecFromPrev,
            @NotEmpty List<@NotNull UUID> equipmentIds)
            implements Strict {}

    public record RouteWrite(
            @PositiveOrZero Integer version,
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull Layer layer,
            @NotNull UUID ownerOrgId,
            @NotNull UUID teamOrgId,
            @PositiveOrZero Integer minPointIntervalSec,
            @NotNull Boolean enabled,
            @NotEmpty List<@NotNull @Valid RouteStop> points)
            implements Strict {}

    public record GroupWrite(
            @PositiveOrZero Integer version,
            @NotBlank @Size(max = 40) String code,
            @NotBlank @Size(max = 100) String name,
            @NotNull Layer layer,
            @NotNull UUID ownerOrgId,
            UUID checkpointId,
            @NotNull Boolean enabled,
            @NotEmpty List<@NotNull UUID> equipmentIds)
            implements Strict {}

    public record StopView(
            UUID id,
            int seq,
            CheckpointView checkpoint,
            Integer minSecFromPrev,
            List<EquipmentChoice> equipments) {}

    public record RouteView(
            UUID id,
            int version,
            String code,
            String name,
            Layer layer,
            UUID ownerOrgId,
            UUID teamOrgId,
            String teamName,
            Integer minPointIntervalSec,
            boolean enabled,
            List<StopView> points,
            List<String> availableActions) {}

    public record GroupView(
            UUID id,
            int version,
            String code,
            String name,
            Layer layer,
            UUID ownerOrgId,
            CheckpointView checkpoint,
            boolean enabled,
            List<EquipmentChoice> equipments,
            List<String> availableActions) {}
}
