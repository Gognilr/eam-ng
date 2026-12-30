package com.plant.eam.project.api;

import com.plant.eam.asset.api.EquipmentCreateRequest;
import com.plant.eam.maint.api.ProjectExecutionApi.Control;
import com.plant.eam.project.api.ProjectModel.Expense;
import com.plant.eam.specialty.api.ProfessionalEvidenceApi.Conclusion;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class Turnaround {
    private Turnaround() {}

    @Schema(name = "TurnaroundInput")
    public static class Input {
        public Integer version, sourceVersion, percent;
        public UUID actor,
                device,
                ink,
                target,
                equipment,
                source,
                person,
                file,
                order,
                item,
                location,
                signature;
        public String kind, title, note, reason, measure, code, group, reference;
        public BigDecimal cost;
        public LocalDate date;
        public OffsetDateTime observed;
        public Boolean before;
        public List<Selection> selection;
        public List<TaskPlan> tasks;
        public List<Dependency> edges;
        public List<BlindSpec> blinds;
        public Map<String, UUID> assignment;
        public Map<String, String> responses;
        public List<String> requirements;
        public EquipmentCreateRequest asset;
    }

    @Schema(name = "ScopeSelection")
    public record Selection(UUID id, int version) {}

    public static class ScopeLine {
        public UUID id, equipment, location, source, reviewer, item;
        public Integer sourceVersion;
        public String kind, title, status, opinion, specialty;
        public BigDecimal cost;
    }

    public record ScopeDecision(
            UUID line,
            String action,
            UUID approval,
            String reason,
            String outcome,
            OffsetDateTime at) {}

    public record TaskPlan(
            UUID item, UUID order, String group, int days, UUID executor, BigDecimal hours) {}

    @Schema(name = "TaskDependency")
    public record Dependency(UUID from, UUID to, String relation, int lag) {}

    public record TaskWindow(int earliest, int latest, int slack) {}

    public record WeightedProgress(double actual, double planned, double deviation) {}

    public record Network(
            Map<UUID, TaskWindow> windows,
            Map<String, WeightedProgress> groups,
            WeightedProgress total,
            List<UUID> delayed,
            int days) {}

    public record DayReport(
            UUID item,
            UUID order,
            int originalVersion,
            LocalDate day,
            int percent,
            UUID actor,
            OffsetDateTime observed,
            OffsetDateTime received,
            String content) {}

    public record BlindSpec(
            String code,
            UUID location,
            String pipe,
            String specification,
            String material,
            String medium,
            String temperature,
            String pressure,
            UUID installer,
            UUID remover) {}

    public record BlindEntry(
            String state,
            UUID actor,
            OffsetDateTime observed,
            OffsetDateTime received,
            UUID photo,
            String note) {}

    public static class Blind {
        public UUID id, confirmedBy;
        public BlindSpec spec;
        public String state = "WAIT_INSTALL", basis;
        public List<BlindEntry> history = new ArrayList<>();
    }

    public record SiteResource(
            UUID id,
            String kind,
            String title,
            BigDecimal quantity,
            UUID company,
            UUID file,
            String note) {}

    public record FollowUp(UUID actor, OffsetDateTime at, String content) {}

    @Schema(name = "ProjectFinding")
    public static class Finding {
        public UUID id, check, photo, owner, closedBy, proof, item, order;
        public String kind, task, measure, conclusion;
        public boolean before;
        public LocalDate due;
        public List<FollowUp> log = new ArrayList<>();
    }

    public record SafetyCheck(
            UUID id,
            String category,
            String title,
            UUID person,
            String result,
            String note,
            OffsetDateTime observed,
            OffsetDateTime received) {}

    public record ReviewTemplate(
            String type, UUID location, int version, Map<String, String> entries) {}

    public record ItemProof(
            UUID clearance,
            UUID item,
            UUID order,
            UUID completion,
            UUID decision,
            int orderVersion,
            UUID reviewer,
            String opinion,
            UUID file,
            Map<String, Conclusion> evidence) {}

    @Schema(name = "ProjectSubmission")
    public record Submission(String category, UUID equipment, UUID file, String title) {}

    public static class NewAsset {
        public UUID id, confirmedBy, equipment, author, review, applicant, signature;
        public String code;
        public EquipmentCreateRequest input;
    }

    public record SignOff(UUID actor, UUID original, String record, OffsetDateTime at) {}

    @Schema(name = "TurnaroundDossier")
    public static class Dossier {
        public boolean frozen, archived;
        public int baseline, applied;
        public UUID finalClearance,
                commander,
                scopePin,
                approval,
                signature,
                approvalProof,
                clearance;
        public String gate, pssr = "DRAFT", reviewNumber, opinion;
        public LocalDate started, finished;
        public int reviewVersion;
        public List<ScopeLine> pool = new ArrayList<>();
        public List<ScopeDecision> decisions = new ArrayList<>();
        public List<TaskPlan> tasks = new ArrayList<>();
        public List<Dependency> edges = new ArrayList<>();
        public List<DayReport> daily = new ArrayList<>();
        public List<Blind> blinds = new ArrayList<>();
        public List<SiteResource> resources = new ArrayList<>();
        public List<FindingsMeeting> meetings = new ArrayList<>();
        public List<Finding> issues = new ArrayList<>();
        public List<SafetyCheck> checks = new ArrayList<>();
        public Map<UUID, List<String>> requirements = new LinkedHashMap<>();
        public Map<UUID, Map<String, Conclusion>> evidence = new LinkedHashMap<>();
        public Map<UUID, ItemProof> accepted = new LinkedHashMap<>();
        public List<Submission> documents = new ArrayList<>();
        public List<NewAsset> assets = new ArrayList<>();
        public Map<UUID, UUID> retired = new LinkedHashMap<>();
        public List<String> required = new ArrayList<>();
        public Map<String, String> applicability = new LinkedHashMap<>();
        public SignOff trial, acceptance, handover, evaluation;
        public Map<String, String> evaluationNotes = new LinkedHashMap<>();
        public Map<UUID, String> contractors = new LinkedHashMap<>();
    }

    public record FindingsMeeting(OffsetDateTime at, UUID chair, String record) {}

    public record TurnaroundSummary(
            long planDays,
            Long actualDays,
            Long deviation,
            Expense costs,
            long completed,
            BigDecimal changeRate,
            long safety,
            long quality,
            long carried,
            long changes,
            long approvedVisas) {}

    public record TurnaroundBoard(
            UUID project,
            int version,
            String stage,
            OffsetDateTime refreshed,
            Dossier data,
            Network network,
            TurnaroundSummary summary,
            Map<UUID, List<Control>> controls,
            List<String> warnings,
            ReviewTemplate template,
            List<String> availableActions) {}

    public record SiteWindow(
            UUID actor,
            UUID device,
            UUID project,
            int version,
            OffsetDateTime refreshed,
            List<SiteBlind> blinds,
            List<SafetyCheck> checks,
            List<DayReport> daily,
            List<UUID> orders,
            List<String> availableActions) {}

    public record SiteBlind(
            UUID id,
            BlindSpec spec,
            String state,
            boolean confirmed,
            List<BlindEntry> history,
            List<String> availableActions) {}

    public record SiteNote(
            UUID actor,
            UUID device,
            int version,
            UUID target,
            String kind,
            UUID item,
            UUID order,
            Integer percent,
            Integer sourceVersion,
            OffsetDateTime observed,
            UUID file,
            String title,
            String note,
            UUID person,
            LocalDate date,
            String measure,
            Boolean before) {}
}
