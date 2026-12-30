package com.plant.eam.moc.api;

import java.time.*;
import java.util.*;

public final class MocModel {
    private MocModel() {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "MocRevision")
    public record Revision(
            int version, String action, OffsetDateTime at, UUID actor, UUID revision) {}

    public static class MocFile {
        public UUID id, owner, equipment, location, applicant, sourceId, approval;
        public String number, title, type, specialty, domain, status, sourceType;
        public Integer sourceVersion;
        public int version = -1;
        public String content, reason, level, method, flow, conclusion, opinion;
        public boolean temporary, emergency, affectsSis, special, pssr, approved, restored;
        public LocalDate expireOn, extension, reminded, expired;
        public OffsetDateTime deadline;
        public UUID flowPin, levelPin, lastApproval;
        public List<Affected> affected = new ArrayList<>();
        public List<Risk> risks = new ArrayList<>();
        public List<MocTask> tasks = new ArrayList<>();
        public List<String> checklist = new ArrayList<>();
        public List<CheckResult> verification = new ArrayList<>();
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "MocAffected")
    public record Affected(String kind, UUID id, String description) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "MocRisk")
    public record Risk(String hazard, String consequence, String measure, UUID owner) {}

    public record MocTask(
            UUID id,
            String kind,
            String content,
            UUID owner,
            LocalDate due,
            String linkType,
            UUID linkId,
            String result,
            OffsetDateTime doneAt) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "MocCheckResult")
    public record CheckResult(String item, String result, String note) {}

    public record MocDraft(
            UUID equipment,
            UUID location,
            String type,
            String title,
            String content,
            String reason,
            boolean sameKind,
            boolean temporary,
            LocalDate expireOn,
            boolean emergency,
            boolean affectsSis,
            List<Affected> affected) {}

    public record MocCommand(
            int version,
            MocDraft draft,
            List<Risk> risks,
            String note,
            String template,
            MocTask task,
            UUID taskId,
            List<CheckResult> checks,
            LocalDate extension) {}

    public record MocTemplate(String code, int version, List<String> items) {}

    public record MocView(MocFile file, List<String> availableActions, List<Revision> history) {}

    public record MocBoard(
            List<MocFile> rows,
            List<MocTemplate> templates,
            Map<String, String> types,
            List<String> availableActions) {}
}
