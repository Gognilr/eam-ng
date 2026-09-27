package com.plant.eam.approval.api;

import java.util.UUID;

public record ApprovalCompleted(
        UUID instanceId,
        String docType,
        UUID docId,
        String gateCode,
        ApprovalResult result,
        String lastOpinion) {
    public static final String TYPE = "approval.instance.completed";
}
