package com.plant.eam.contractor.app;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class GateForms {
    private GateForms() {}

    public record Entrant(@NotNull UUID personId, @NotNull Set<@NotBlank String> certificates) {}

    public record Carried(
            @NotBlank String name,
            @Positive @NotNull BigDecimal quantity,
            @NotBlank String unit,
            @NotNull @Pattern(regexp = "TOOL|ELECTRONIC|CAMERA|OTHER") String category,
            boolean explosionProof) {}

    public record EntryInput(
            @NotNull UUID operationId,
            @NotNull UUID companyId,
            UUID parentId,
            @NotNull @Pattern(regexp = "CONSTRUCTION|SERVICE|INSPECTION") String entryType,
            @NotBlank String purpose,
            @NotNull LocalDate validFrom,
            @NotNull LocalDate validTo,
            UUID escortId,
            @NotEmpty List<@NotNull UUID> locations,
            @NotEmpty List<@NotNull @Valid Entrant> persons,
            @NotNull List<@NotNull @Valid Carried> items) {}

    public record GateCommand(
            @NotNull UUID operationId, @NotNull Integer version, LocalDate until, String reason) {}

    public record Zone(UUID locationId, String name, String groupCode, boolean keyArea) {}

    public record Requirement(
            UUID ruleId, Set<String> levels, boolean escortRequired, boolean canBeWorker) {}

    public record Original(EntryInput input, List<Zone> zones) {}

    public record GateReview(String stage, UUID instanceId, String result, UUID completionId) {}

    public record GatePerson(UUID id, String name, boolean qualified, boolean trained) {}

    public record EntryCard(
            UUID id,
            String number,
            String status,
            int version,
            String company,
            EntryInput input,
            String escort,
            LocalDate validTo,
            List<Zone> zones,
            List<GatePerson> people,
            boolean leaderRequired,
            List<GateReview> reviews,
            List<String> availableActions) {}

    public record Badge(
            UUID id,
            UUID personId,
            UUID entryId,
            String number,
            String code,
            String name,
            String company,
            String entryType,
            LocalDate validFrom,
            LocalDate validTo,
            String escort,
            String status,
            String photo,
            List<Zone> zones,
            List<Carried> items,
            int version,
            List<String> availableActions) {
        public String toString() {
            return "受控准入证";
        }
    }

    public record Occupant(
            UUID personId,
            String name,
            String company,
            UUID locationId,
            String area,
            String number,
            OffsetDateTime enteredAt,
            boolean expired) {}

    public record Visit(
            String name,
            String number,
            String area,
            String direction,
            String source,
            OffsetDateTime occurredAt,
            OffsetDateTime receivedAt) {}

    public record Muster(
            List<Occupant> people, List<Visit> history, int visits, int distinctPeople) {}

    public record GateItem(
            @NotBlank String name,
            @NotBlank String unit,
            @Positive @NotNull @Digits(integer = 10, fraction = 4) BigDecimal quantity,
            String serial) {}

    public record MaterialInput(
            @NotNull UUID operationId,
            @NotNull UUID companyId,
            UUID entryId,
            @NotNull @Pattern(regexp = "GOODS|LOAN|RETURN_GOODS|SCRAP|OTHER") String kind,
            @NotBlank String reason,
            LocalDate expectedBack,
            @PositiveOrZero @Digits(integer = 14, fraction = 2) BigDecimal totalValue,
            @NotEmpty List<@Valid @NotNull GateItem> lines) {}

    public record MaterialLine(
            UUID id,
            String name,
            String unit,
            String serial,
            BigDecimal planned,
            BigDecimal received,
            BigDecimal outbound,
            BigDecimal returned,
            BigDecimal remaining) {}

    public record Pick(
            @NotNull UUID lineId,
            @NotNull @Positive @Digits(integer = 10, fraction = 4) BigDecimal quantity,
            String serial) {}

    public record Move(
            UUID id,
            String direction,
            OffsetDateTime at,
            UUID guard,
            List<Pick> lines,
            String anomaly,
            boolean photo) {}

    public record MaterialCard(
            UUID id,
            String number,
            String code,
            String company,
            String kind,
            String reason,
            String status,
            int version,
            String workOrder,
            String accessories,
            LocalDate expectedBack,
            boolean overdue,
            List<MaterialLine> lines,
            List<Move> moves,
            List<GateReview> reviews,
            List<String> availableActions) {}

    public record GateWrite(
            @NotNull UUID operationId,
            @NotNull Integer version,
            @NotBlank String code,
            @NotNull @Pattern(regexp = "IN|OUT|RETURN|ANOMALY") String direction,
            UUID locationId,
            @NotBlank @Size(max = 100) String gatePoint,
            @NotNull List<@Valid @NotNull Pick> lines,
            @Size(max = 300) String anomaly,
            String photo,
            @NotNull OffsetDateTime occurredAt,
            UUID deviceId) {
        public String toString() {
            return "出入核验";
        }
    }

    public record GateReceipt(UUID id, String outcome) {}

    public record GateWindow(
            OffsetDateTime cachedAt,
            String mode,
            boolean manual,
            UUID deviceId,
            List<Badge> badges,
            List<MaterialCard> materials) {}

    public record GateLookup(String code) {
        public String toString() {
            return "扫码核验";
        }
    }

    public record Mapping(
            @NotNull UUID locationId,
            @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String code,
            boolean keyArea,
            boolean enabled,
            Integer version) {}

    public record GateMap(
            UUID locationId,
            String name,
            String code,
            boolean keyArea,
            boolean enabled,
            int version) {}

    public record GrantRow(
            UUID personId,
            UUID passId,
            String groupCode,
            boolean desired,
            String state,
            LocalDate until,
            OffsetDateTime receiptAt) {}

    public record Difference(
            UUID personId, String groupCode, LocalDate expected, LocalDate actual) {}

    public record AccessReport(
            String mode,
            String status,
            boolean manual,
            List<GateMap> mappings,
            List<GrantRow> grants,
            List<Difference> differences) {}

    public record GateEvent(
            @NotBlank @Size(max = 100) String eventKey,
            @NotNull UUID passId,
            @NotNull UUID locationId,
            @NotBlank String point,
            @NotNull @Pattern(regexp = "IN|OUT") String direction,
            @NotNull OffsetDateTime at) {}

    public record EventFile(@NotEmpty @Size(max = 5000) List<@NotNull @Valid GateEvent> events) {}

    public record VideoLink(boolean enabled, String url) {}
}
