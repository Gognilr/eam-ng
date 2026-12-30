package com.plant.eam.specialty.api;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** 台账与命令分开传输。当前定值、状态、证书与统计量只由服务端写入。 */
public final class ProfessionalModel {
    private ProfessionalModel() {}

    public record Standard(String item, String unit, BigDecimal low, BigDecimal high) {}

    public static class SpecPlan {
        public String kind, code, part, basis, agency, method, unit, segment, area, voltage;
        public UUID equipment, responsible, classification;
        public LocalDate due, baseline;
        public Integer months;
        public BigDecimal original, minimum;
        public List<Standard> standards;
        public List<String> checklist;
        public String system, grade, logic, effect, sil, initial;
        public Boolean required, sis;
        public String component, medium, region;
        public Boolean accessible;
        public String isotope, maker, category;
        public BigDecimal activity;
        public String material, size, line, sequence, projectQualification;
        public Boolean heatRequired;
    }

    public static class SpecInput {
        public UUID operation, actor, device, instrument, person, attachment, source;
        public Integer version, sourceVersion, mocVersion, months;
        public OffsetDateTime observed;
        public String code,
                note,
                report,
                conclusion,
                method,
                unit,
                segment,
                setting,
                orderType,
                priority,
                stop,
                grade,
                sourceType;
        public String license, coverage, agency, standard, point;
        public BigDecimal value, original, minimum, swell, hours, cost, ratio;
        public LocalDate baseline, expires, due;
        public List<BigDecimal> readings;
        public List<Boolean> checks;
    }

    public record SpecCreate(UUID operation, SpecPlan plan) {}

    public record SpecUpload(UUID id, SpecInput input) {}

    public record SpecTrend(BigDecimal shortRate, BigDecimal longRate, BigDecimal life) {}

    public record SpecTest(String item, BigDecimal reading, String unit, boolean passed) {}

    public static class SpecFile {
        public UUID id, owner, location, installation, unit, creator, registration;
        public String equipmentCode, equipmentName, specialty, domain, status, number, criticality;
        public int version = -1;
        public SpecPlan plan;
        public OffsetDateTime created, observed, found, changed;
        public LocalDate due;
        public String result, finding, report, alert, suggestion;
        public UUID attachment, certificate, order, rule;
        public List<SpecTest> tests;
        public String setting, proposed, reason, mocNumber, approvalOpinion;
        public UUID moc, approval, executor, applicant;
        public Integer originVersion, mocVersion;
        public boolean pending;
        public SpecTrend trend;
        public BigDecimal last, threshold;
        public LocalDate lastDate, firstDue, finalDue, firstRepair, repaired, licenseUntil;
        public UUID leak, backlog, welder, weldOrg, source;
        public String radiationStatus, license, sourceType, method, standard, grade, agency, heat;
        public Integer sourceVersion;
        public BigDecimal ratio;
        public Boolean firstPass;
        public int repairs, round;
    }

    public record SpecEntry(
            UUID id,
            int version,
            String action,
            UUID operator,
            OffsetDateTime at,
            SpecInput input,
            SpecFile snapshot) {}

    public record SpecDetail(
            SpecFile file, List<SpecEntry> history, List<String> availableActions) {}

    public record SpecRate(
            String kind,
            String group,
            int numerator,
            int denominator,
            BigDecimal percent,
            int missing) {}

    public record SpecBoard(
            List<SpecFile> rows,
            List<String> availableActions,
            List<SpecRate> rates,
            OffsetDateTime asOf) {}

    public record SpecPerson(UUID id, String name) {}

    public record SpecJob(
            UUID id,
            int version,
            String kind,
            String code,
            String equipment,
            String part,
            LocalDate due,
            String unit,
            String method,
            String segment,
            List<Standard> standards,
            List<String> checklist,
            List<String> availableActions,
            BigDecimal previous,
            LocalDate previousDate,
            BigDecimal threshold,
            LocalDate firstDue,
            LocalDate finalDue,
            String result,
            String status) {}

    public record SpecWindow(UUID actor, UUID device, List<SpecJob> tasks) {}

    public record SpecReceipt(
            UUID operation,
            UUID id,
            int version,
            String result,
            String status,
            OffsetDateTime recorded) {}
}
