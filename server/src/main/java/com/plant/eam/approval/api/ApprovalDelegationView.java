package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ApprovalDelegationView(
        UUID id,
        UUID toUserId,
        List<String> docTypes,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String reason,
        String status,
        long version) {
    public ApprovalDelegationView {
        docTypes = docTypes == null ? null : List.copyOf(docTypes);
    }
}
