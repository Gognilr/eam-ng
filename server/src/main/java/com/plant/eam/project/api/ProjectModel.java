package com.plant.eam.project.api;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public final class ProjectModel {
    private ProjectModel() {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectRevision")
    public record Revision(
            int version, String action, OffsetDateTime at, UUID actor, UUID revision) {}

    public static class ProjectFile {
        public UUID id, owner, equipment, location, applicant, sourceId, approval;
        public String number, title, type, specialty, domain, status, sourceType;
        public Integer sourceVersion;
        public int version = -1;
        public ProjectType settings;
        public UUID manager, moc, flowPin, changePin;
        public Integer mocVersion;
        public String necessity, design, budgetNote, previous, approvalGate, opinion;
        public Map<String, String> extra = Map.of();
        public BigDecimal estimate, budget;
        public LocalDate start, end;
        public List<Contract> contracts = new ArrayList<>();
        public List<Review> reviews = new ArrayList<>();
        public List<Briefing> briefings = new ArrayList<>();
        public List<Milestone> milestones = new ArrayList<>();
        public List<Subitem> items = new ArrayList<>();
        public List<Variation> changes = new ArrayList<>();
        public List<Allocation> allocations = new ArrayList<>();
        public List<Acceptance> acceptance = new ArrayList<>();
        public List<MachineRef> machines = new ArrayList<>();
        public List<String> notes = new ArrayList<>();
    }

    public record ProjectType(
            String code,
            String name,
            int version,
            boolean enabled,
            List<String> stages,
            boolean needsMoc,
            boolean needsPssr,
            boolean turnaround,
            boolean designApproval,
            String progress,
            String numbering,
            List<String> fields,
            List<String> requiredDocs,
            String pssrTemplate) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectApplication")
    public record Application(
            UUID equipment,
            UUID location,
            String type,
            String title,
            String necessity,
            UUID manager,
            BigDecimal estimate,
            LocalDate start,
            LocalDate end,
            Map<String, String> extra,
            UUID backlog,
            Integer backlogVersion) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectMachineRef")
    public record MachineRef(
            UUID item, UUID company, UUID pass, UUID line, String serial, UUID equipment) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectContract")
    public record Contract(
            UUID id, String number, String winner, UUID company, BigDecimal amount) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectReview")
    public record Review(
            int revision,
            String proposal,
            UUID submittedBy,
            String result,
            UUID reviewer,
            String opinion) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectBriefing")
    public record Briefing(
            UUID id,
            int revision,
            String kind,
            String content,
            UUID company,
            List<UUID> attendees,
            List<UUID> signed,
            UUID presenter) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectMilestone")
    public record Milestone(
            UUID id,
            String title,
            LocalDate planned,
            LocalDate actual,
            int percent,
            LocalDate notified) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectSubitem")
    public record Subitem(
            UUID id,
            String title,
            UUID equipment,
            UUID location,
            UUID backlog,
            Integer backlogVersion,
            UUID order,
            int percent,
            UUID completion,
            OffsetDateTime completedAt) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectVariation")
    public record Variation(
            UUID id,
            String no,
            String kind,
            String note,
            BigDecimal amount,
            UUID contract,
            UUID person,
            UUID signature,
            UUID moc,
            int sourceVersion,
            String status,
            UUID instance,
            String opinion) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectAllocation")
    public record Allocation(
            UUID line, UUID contract, boolean included, String basis, UUID confirmedBy) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectAcceptance")
    public record Acceptance(
            UUID id,
            UUID item,
            String kind,
            String result,
            String note,
            UUID company,
            UUID person,
            UUID signature,
            UUID reviewer) {}

    public record ProjectCommand(
            int version,
            String note,
            String kind,
            UUID target,
            UUID item,
            UUID company,
            UUID person,
            List<UUID> people,
            UUID equipment,
            UUID backlog,
            Integer sourceVersion,
            LocalDate date,
            LocalDate actual,
            Integer percent,
            String reference,
            BigDecimal amount,
            Boolean flag,
            Application application) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectFieldInk")
    public record FieldInk(
            int version,
            UUID target,
            UUID person,
            UUID pass,
            int passVersion,
            boolean matched,
            UUID image,
            UUID ink) {}

    public record ProjectLine(
            UUID id,
            String kind,
            String reference,
            UUID order,
            BigDecimal amount,
            Allocation allocation) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectExpense")
    public record Expense(
            BigDecimal budget,
            BigDecimal actual,
            BigDecimal trial,
            boolean complete,
            List<ProjectLine> lines) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ProjectSiteCheck")
    public record SiteCheck(UUID item, String state, List<String> missing) {}

    public record ProjectView(
            ProjectFile file,
            List<String> availableActions,
            List<Revision> history,
            List<SiteCheck> readiness,
            Map<UUID, Long> delayDays,
            Expense expenses,
            List<com.plant.eam.maint.api.ProjectExecutionApi.Work> orders) {}

    public record ProjectBoard(
            List<ProjectFile> rows, List<ProjectType> types, List<String> availableActions) {}
}
