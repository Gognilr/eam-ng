package com.plant.eam.approval.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ApprovalFlowApi {
    List<ApprovalFlowDraftView> list();

    ApprovalFlowDraftView draft(String flowCode);

    ApprovalFlowDraftView saveDraft(
            String flowCode, ApprovalFlowDefinition definition, long expectedVersion);

    ApprovalFlowDraftView publish(
            String flowCode, UUID versionId, long expectedVersion, String changeNote);

    ApprovalFlowSimulation simulate(
            String flowCode, String docType, UUID applicantUserId, Map<String, Object> facts);
}
