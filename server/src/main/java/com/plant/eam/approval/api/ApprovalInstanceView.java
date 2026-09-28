package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ApprovalInstanceView(
        UUID id,
        String docType,
        UUID docId,
        String docNo,
        String docTitle,
        String gateCode,
        String flowCode,
        Integer flowVersionNo,
        String status,
        UUID applicantUserId,
        OffsetDateTime startedAt,
        OffsetDateTime endedAt,
        List<ApprovalTaskView> tasks,
        List<ApprovalHistoryItem> history) {
    public ApprovalInstanceView {
        tasks = tasks == null ? List.of() : List.copyOf(tasks);
        history = history == null ? List.of() : List.copyOf(history);
    }
}
