package com.plant.eam.approval.api;

import java.util.UUID;

public record ApprovalFlowDraftView(
        UUID flowId,
        UUID versionId,
        int versionNo,
        long version,
        String status,
        ApprovalFlowDefinition definition) {}
