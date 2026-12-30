package com.plant.eam.pm.api;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class PmModel {
    private PmModel() {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmPart")
    public record Part(
            @NotBlank String code,
            @NotBlank String name,
            @NotBlank String unit,
            @NotNull @Positive BigDecimal quantity) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmStep")
    public record Step(
            @NotBlank String section,
            @NotBlank String text,
            String standard,
            boolean measured,
            BigDecimal lower,
            BigDecimal upper,
            @Pattern(regexp = "H|W|R") String control,
            boolean acceptance) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmWork")
    public record Work(
            @NotBlank @Size(max = 460) String title,
            @NotBlank String level,
            @Pattern(regexp = "UNIT|SWITCH") String stop,
            @NotNull @Positive BigDecimal hours,
            @NotNull @PositiveOrZero BigDecimal cost,
            @NotNull List<@NotBlank String> permits,
            @NotNull List<@NotNull @Valid Part> parts) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmBacklog")
    public record Backlog(
            @NotNull UUID equipment, @NotNull @Valid Work work, @NotBlank String priority) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmProcedure")
    public record Procedure(
            @NotNull UUID classification,
            @NotNull @Valid Work work,
            @NotNull LocalDate effective,
            @NotBlank String cycle,
            @NotEmpty List<@NotNull @Valid Step> steps,
            String scope) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmStandard")
    public record Standard(
            @NotNull UUID classification,
            UUID equipment,
            @NotBlank String point,
            @NotNull @Valid Work work,
            @Pattern(regexp = "FLOATING|FIXED") @NotNull String mode,
            boolean statutory,
            @Positive Integer interval,
            @Pattern(regexp = "DAY|WEEK|MONTH|YEAR") String unit,
            @Min(1) @Max(12) Integer month,
            LocalDate firstDate,
            @Positive BigDecimal runtimeHours,
            @PositiveOrZero BigDecimal firstHours,
            UUID checkItem,
            String severity,
            UUID post,
            String failureMode) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmApplication")
    public record Application(
            String point, String title, Standard standard, UUID rule, boolean manual) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmDue")
    public record Due(
            UUID scheduleId,
            UUID anomaly,
            UUID rule,
            String type,
            String point,
            Work work,
            UUID post,
            boolean statutory,
            int deferrals,
            UUID backlog,
            UUID procedure,
            UUID request) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmDeferral")
    public record Deferral(
            @NotEmpty List<@NotNull UUID> ids,
            @NotBlank String reasonCode,
            @NotBlank @Size(max = 230) String reason,
            @NotNull @Pattern(regexp = "DEFER|SKIP") String action,
            LocalDate until) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmPlan")
    public record Plan(
            @NotBlank String title,
            @NotNull @Pattern(regexp = "ANNUAL|MONTHLY") String type,
            @NotNull LocalDate start) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmItem")
    public record Item(
            @NotNull UUID equipment,
            @Valid @NotNull Work work,
            @NotNull UUID executor,
            @NotNull LocalDate start,
            @NotNull LocalDate end,
            UUID backlog,
            UUID annual) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmScheduleLine")
    public record ScheduleLine(Item item, UUID procedure, Work estimate) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmChange")
    public record Change(
            @NotNull @Pattern(regexp = "ADD|EDIT|CANCEL|DEFER") String type,
            UUID item,
            @Valid Item proposed,
            @NotBlank String reason,
            @NotNull Integer version) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmCapacity")
    public record Capacity(@NotNull UUID executor, @NotNull @Positive BigDecimal dailyHours) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmOil")
    public record Oil(
            @NotBlank String grade,
            @NotBlank String category,
            @NotBlank String code,
            @NotBlank String unit) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmPoint")
    public record Point(
            @NotNull UUID equipment,
            @NotBlank String point,
            @NotNull UUID checkpoint,
            @NotNull UUID oil,
            @Positive @NotNull BigDecimal refill,
            @Positive @NotNull Integer refillDays,
            @NotNull LocalDate refillDate,
            @Positive @NotNull BigDecimal change,
            @Positive @NotNull Integer changeDays,
            @NotNull LocalDate changeDate,
            UUID org,
            UUID post) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmLubrication")
    public record LubeSpecification(
            Point standard, Oil oil, int checkpointVersion, UUID refill, UUID change) {}

    public record LubeTask(
            UUID id,
            int version,
            String equipment,
            String point,
            String type,
            LocalDate originalDate,
            LocalDate due,
            UUID oilId,
            String grade,
            String unit,
            BigDecimal quantity,
            UUID checkpoint,
            List<String> availableActions) {}

    public record LubeInput(
            @NotNull UUID opId,
            @NotNull Integer version,
            @NotNull UUID oilId,
            @NotNull @Positive @Digits(integer = 12, fraction = 4) BigDecimal quantity,
            @NotBlank String nfc,
            @NotNull OffsetDateTime capturedAt,
            String abnormal,
            String note,
            List<UUID> photos) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PmOilUse")
    public record OilUse(
            UUID task,
            UUID oilId,
            Oil oil,
            String point,
            String type,
            BigDecimal quantity,
            OffsetDateTime capturedAt,
            UUID person,
            UUID terminal,
            UUID checkpoint,
            int tagVersion,
            String abnormal,
            String note,
            List<UUID> photos,
            boolean onTime) {}

    public record PmAction(
            @NotNull Integer version,
            String reason,
            UUID target,
            LocalDate date,
            Map<UUID, String> explanations) {}

    public record PmView(
            String kind,
            UUID id,
            int version,
            String title,
            String status,
            UUID equipment,
            UUID unit,
            UUID parent,
            LocalDate originalDate,
            BigDecimal originalHours,
            LocalDate start,
            LocalDate end,
            UUID order,
            UUID destination,
            tools.jackson.databind.JsonNode detail,
            List<String> availableActions) {}

    public record PmBoard(
            List<PmView> rows, List<String> availableActions, List<String> warnings) {}
}
