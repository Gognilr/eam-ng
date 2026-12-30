package com.plant.eam.hazard.api;

import static com.plant.eam.hazard.api.HazardModel.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class PreventionModel {
    private PreventionModel() {}

    public record Participant(@NotNull UUID person, UUID company, @NotBlank String behavior)
            implements Strict {}

    public record Governance(
            @NotNull Integer version,
            @Size(max = 2000) String note,
            String level,
            List<String> criteria,
            List<String> commitments,
            UUID org,
            UUID person,
            OffsetDateTime dueAt,
            List<@Valid @NotNull HazardPhoto> files,
            @Valid com.plant.eam.pm.api.PmModel.Backlog backlog)
            implements Strict {
        public List<HazardPhoto> evidence() {
            return files == null ? List.of() : files;
        }
    }

    public record HazardTrail(
            int version,
            String action,
            String state,
            OffsetDateTime at,
            UUID actor,
            String note,
            List<UUID> files,
            UUID signature,
            String evidence) {}

    public record ViolationBalance(
            UUID source,
            UUID company,
            UUID person,
            String behavior,
            int points,
            boolean reversed,
            boolean matched) {}

    public record HazardHistory(
            HazardView original,
            List<HazardTrail> history,
            List<ViolationBalance> violations,
            UUID target,
            String targetType,
            UUID approval,
            boolean supervised,
            OffsetDateTime temporaryAt,
            List<UUID> after) {}

    public record Criterion(
            String code, String content, String standard, boolean enabled, Integer version)
            implements Strict {}

    public record CheckVisit(
            String title,
            String kind,
            String organization,
            String reference,
            LocalDate date,
            String inspectors)
            implements Strict {}

    public record VisitView(
            UUID id,
            CheckVisit visit,
            int version,
            String status,
            List<UUID> issues,
            List<String> availableActions) {}

    public record ExternalIssue(@NotNull Integer version, @NotNull @Valid HazardReport report)
            implements Strict {}

    public record HazardFeedback(
            UUID id, CheckVisit visit, List<HazardHistory> issues, OffsetDateTime generatedAt) {}

    public record ActRow(UUID user, BigDecimal points, long reports, long valid) {}

    public record ActSheet(String period, List<ActRow> rows, OffsetDateTime generatedAt) {}

    public record HazardTools(
            List<String> availableActions,
            List<Criterion> criteria,
            List<HazardChoice> ratings,
            List<HazardChoice> behaviors,
            BigDecimal personalPoints,
            List<VisitView> inspections) {}

    public record RiskMethod(
            String code,
            String name,
            List<String> factors,
            List<List<BigDecimal>> choices,
            List<List<BigDecimal>> matrix,
            List<BigDecimal> limits,
            boolean enabled,
            Integer version)
            implements Strict {}

    public record RiskTarget(
            String code,
            String name,
            UUID owner,
            UUID equipment,
            UUID location,
            String workType,
            UUID mainOwner,
            UUID technicalOwner,
            UUID operator)
            implements Strict {}

    public record RiskMeasure(String category, String content, String referenceType, UUID reference)
            implements Strict {}

    public record RiskAssessment(
            @NotNull @Valid RiskTarget target,
            String unit,
            String event,
            String consequence,
            String method,
            int methodVersion,
            List<BigDecimal> factors,
            @NotNull @Valid RiskMeasure measure)
            implements Strict {}

    public record RiskLine(
            UUID id,
            RiskAssessment detail,
            BigDecimal score,
            String level,
            String highest,
            UUID plan,
            int version) {}

    public record RiskPlan(
            int version,
            UUID equipment,
            UUID checkItem,
            String content,
            @Valid @NotNull com.plant.eam.inspection.api.PlanModel.PlanDefinition definition)
            implements Strict {}

    public record RiskArea(UUID location, List<List<BigDecimal>> polygon) implements Strict {}

    public record HazardMap(String name, UUID image, List<RiskArea> areas, Integer version)
            implements Strict {}

    public record RiskBoard(
            List<RiskMethod> methods,
            List<RiskLine> measures,
            HazardMap map,
            List<String> availableActions) {}
}
