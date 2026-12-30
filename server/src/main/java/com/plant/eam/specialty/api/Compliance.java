package com.plant.eam.specialty.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class Compliance {
    private Compliance() {}

    public record MeterProfile(
            @NotBlank String number,
            @NotBlank String model,
            @NotBlank String range,
            @NotBlank String accuracy,
            @NotBlank String serial,
            @NotBlank String grade,
            @NotBlank String method) {}

    public record StopPlan(
            @NotBlank String stop,
            @Positive @NotNull BigDecimal hours,
            @PositiveOrZero @NotNull BigDecimal cost,
            @NotBlank String priority) {}

    public record Definition(
            @NotBlank String kind,
            @NotBlank String subType,
            @NotBlank String basis,
            @NotNull UUID responsible,
            @Positive Integer months,
            @NotEmpty List<@PositiveOrZero Integer> remindDays,
            boolean outsourced,
            boolean banApplicable,
            @Valid StopPlan shutdown,
            @Valid MeterProfile meter) {}

    public record Enrollment(
            @NotNull UUID operation,
            @NotNull UUID equipment,
            @NotNull @Valid Definition definition,
            LocalDate firstDue,
            boolean forClass) {}

    public record SourceLocation(
            @NotNull UUID operation,
            @NotNull UUID equipment,
            @NotBlank String sourceNo,
            @NotBlank String description) {}

    public record CalibrationPoint(
            @NotNull BigDecimal standard,
            @NotNull BigDecimal before,
            @NotNull BigDecimal after,
            @NotNull @PositiveOrZero BigDecimal tolerance) {}

    public record TestValues(
            BigDecimal setPressure,
            BigDecimal openingPressure,
            BigDecimal reseatPressure,
            String sealTest,
            String sealNo,
            List<@NotNull @Valid CalibrationPoint> points) {}

    public record ComplianceCommand(
            @NotNull UUID operation,
            @Min(0) int version,
            String agency,
            UUID template,
            LocalDate date,
            String conclusion,
            String reportNo,
            UUID fileId,
            LocalDate nextDue,
            String grade,
            @Size(max = 500) String findings,
            String label,
            @Valid TestValues measurements,
            String orderType,
            OffsetDateTime foundAt) {}

    public record CheckBatch(
            @NotNull UUID operation,
            @NotNull UUID template,
            @NotNull LocalDate due,
            @NotEmpty Map<UUID, Integer> tasks) {}

    public record Certificate(
            UUID id,
            int revision,
            String action,
            UUID actor,
            OffsetDateTime recordedAt,
            ComplianceCommand data) {}

    public record ComplianceTask(
            UUID id,
            int version,
            UUID item,
            UUID equipment,
            String code,
            String name,
            UUID classification,
            UUID owner,
            String specialty,
            String domain,
            UUID registration,
            String registerCode,
            Definition definition,
            LocalDate due,
            String status,
            String sendStatus,
            String agency,
            UUID backlog,
            UUID annual,
            UUID order,
            LocalDate completed,
            Boolean onTime,
            boolean overdue,
            boolean blocked,
            List<String> availableActions) {}

    public record TaskHistory(ComplianceTask task, List<Certificate> versions) {}

    public record FieldReading(
            @NotNull UUID operation,
            @NotNull UUID actor,
            @NotNull UUID device,
            @NotBlank String code,
            @NotNull OffsetDateTime observed,
            int version,
            @NotBlank String result,
            @NotBlank @Size(max = 500) String observation) {}

    public record FieldWindow(UUID actor, UUID device, List<ComplianceTask> tasks) {}
}
