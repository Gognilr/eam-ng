package com.plant.eam.permit.api;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** 请求仅含原始输入。分项、签认、时限、现场结论和可用动作由服务器产生。 */
public final class PermitModel {
    private PermitModel() {}

    public record PermitWork(String type, String grade, Map<String, String> fields) {}

    public record PermitPerson(UUID person, UUID company, String role) {}

    public record PermitMachine(
            UUID asset, UUID company, UUID pass, UUID line, String serial, UUID operator) {}

    public record PermitRisk(String step, String hazard, String consequence, String control) {}

    public record PermitPoint(
            String point,
            String method,
            String verify,
            String circuit,
            String kind,
            UUID document) {}

    public record GasPlan(
            String type,
            String point,
            String medium,
            String item,
            String unit,
            BigDecimal low,
            BigDecimal high,
            int minutes,
            Integer interval) {}

    public record PermitPlan(
            UUID order,
            UUID project,
            String task,
            String scheme,
            String emergency,
            String notice,
            String scope,
            String mode,
            String external,
            String urgency,
            Instant start,
            Instant end,
            Instant shiftEnd,
            UUID previous,
            UUID blind,
            String drawing,
            List<PermitWork> works,
            List<PermitRisk> jha,
            List<PermitPerson> people,
            List<PermitMachine> machines,
            List<PermitPoint> points,
            List<UUID> documents,
            List<GasPlan> gases,
            Map<String, String> choices,
            Map<String, String> reasons,
            String box) {}

    public record PermitCreate(UUID operation, PermitPlan plan) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "PermitPart")
    public record Part(
            String type, String grade, String tier, Instant until, List<String> measures) {}

    public record PermitSample(
            int index, UUID meter, String unit, BigDecimal reading, Instant taken) {}

    public record PermitInput(
            UUID operation,
            int version,
            String target,
            String note,
            String outcome,
            String lockNo,
            String tagNo,
            Instant shiftEnd,
            Instant observed,
            PermitSample sample,
            List<String> clauses,
            UUID image,
            UUID ink,
            UUID pass,
            Integer passVersion,
            boolean matched,
            PermitPerson member) {}

    public record PermitCommand(PermitInput input, String pin, String code) {
        public String toString() {
            return "现场凭据已隐藏";
        }
    }

    public record PermitScan(UUID person, String code) {
        public String toString() {
            return "准入凭据已隐藏";
        }
    }

    public record PermitLog(
            UUID operation,
            String action,
            UUID actor,
            UUID person,
            UUID field,
            Instant at,
            UUID signature,
            UUID authority,
            PermitInput input,
            int shift,
            String result) {}

    public record PermitReading(
            PermitSample sample, UUID certificate, UUID tester, Instant received, boolean valid) {}

    public record PermitChoice(
            String action, String target, String title, List<String> clauses, boolean witness) {}

    public record PermitLink(UUID id, String number, String kind, String state, Instant due) {}

    public record PermitPolicy(
            String revision,
            String prefix,
            String heading,
            List<String> copies,
            int hours,
            int minutes,
            Map<String, Integer> guard,
            Map<String, Integer> retest,
            List<BigDecimal> oxygen,
            List<BigDecimal> fuel,
            int recordMinutes,
            List<BigDecimal> lift,
            Map<String, String> tiers,
            Map<String, Integer> limits,
            List<String> shift,
            Map<String, List<String>> fields,
            Map<String, List<String>> measures,
            Map<String, List<String>> approvals,
            Map<String, List<String>> roles,
            Map<String, String> quals,
            Map<String, List<String>> clauses,
            List<PermitRisk> risks,
            List<PermitPoint> templates) {}

    public static class PermitFile {
        public UUID id,
                creator,
                applicant,
                owner,
                location,
                equipment,
                installation,
                basis,
                coordinator;
        public String number, status, tier, equipmentName, locationName, policyVersion, pausedFrom;
        public PermitPlan plan;
        public PermitPolicy policy;
        public int version, shift;
        public boolean frozen;
        public Instant created, deadline, shiftEnd, started, paused, guarded, closed;
        public List<Part> parts = new ArrayList<>();
        public List<PermitPerson> roster = new ArrayList<>();
        public List<String> approvals = new ArrayList<>();
        public List<PermitLog> history = new ArrayList<>();
        public List<PermitReading> readings = new ArrayList<>();
        public List<UUID> radiation = new ArrayList<>();
        public List<UUID> recipients = new ArrayList<>();
    }

    public record PermitView(
            PermitFile file,
            List<PermitLink> links,
            List<PermitChoice> availableActions,
            List<String> warnings,
            Instant asOf,
            String scan,
            String qr) {}

    public record PermitRow(
            UUID id,
            String number,
            String task,
            String status,
            String tier,
            String mode,
            UUID order,
            Instant deadline,
            boolean frozen,
            List<String> types) {}

    public record PermitDeskView(
            boolean enabled, List<PermitRow> rows, List<String> availableActions, Instant asOf) {}
}
