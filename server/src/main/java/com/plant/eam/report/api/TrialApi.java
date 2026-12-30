package com.plant.eam.report.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public interface TrialApi {
    @Schema(name = "TrialFact")
    record Fact(
            String kind,
            UUID id,
            UUID equipment,
            UUID owner,
            UUID unit,
            String specialty,
            String domain,
            String state,
            String detail,
            BigDecimal amount,
            OffsetDateTime occurred,
            OffsetDateTime received,
            String reference,
            UUID parent) {
        public String key() {
            return kind
                    + "/"
                    + id
                    + switch (kind) {
                        case "SEAL" -> "/" + state;
                        case "RUNTIME" -> "/" + detail;
                        default -> "";
                    };
        }
    }

    record Contribution(
            String source, BigDecimal numerator, BigDecimal denominator, String reason) {}

    @Schema(name = "TrialMetric")
    record Metric(
            String code,
            String name,
            String formula,
            String unit,
            BigDecimal numerator,
            BigDecimal denominator,
            BigDecimal value,
            String note,
            List<Contribution> contributions) {}

    record ManualInput(
            @NotNull UUID operation,
            @NotNull LocalDate month,
            @NotNull UUID owner,
            @NotBlank String specialty,
            @NotBlank String domain,
            @NotBlank String kind,
            @PositiveOrZero BigDecimal numerator,
            @PositiveOrZero BigDecimal denominator,
            @NotBlank @Size(max = 500) String reason,
            @Min(0) int version) {}

    record ManualEntry(
            UUID id,
            int version,
            UUID operator,
            OffsetDateTime recorded,
            boolean locked,
            ManualInput input) {}

    record Calculation(
            String edition,
            LocalDate month,
            OffsetDateTime cutoff,
            List<Metric> metrics,
            Map<String, Fact> sources,
            List<ManualEntry> manual,
            List<String> exclusions,
            boolean publishable) {}

    Calculation calculate(
            LocalDate month,
            UUID owner,
            UUID unit,
            String specialty,
            String domain,
            UUID equipment);

    List<ManualEntry> manual(LocalDate month, UUID owner, String specialty, String domain);

    void lock(
            LocalDate month,
            UUID owner,
            String specialty,
            String domain,
            Map<UUID, Integer> revisions);
}
