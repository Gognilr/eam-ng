package com.plant.eam.approval.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ApprovalQueryApi {
    List<ApprovalTaskView> todo(UUID userId);

    List<ApprovalTaskView> done(UUID userId);

    List<ApprovalCcView> cc(UUID userId);

    Optional<ApprovalInstanceView> current(String docType, UUID docId, String gateCode);

    ApprovalInstanceView instance(UUID instanceId);

    List<ApprovalHistoryItem> history(String docType, UUID docId);
}
