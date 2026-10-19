package com.plant.eam.approval.api;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ApprovalDelegationCommand(
        UUID toUserId,
        List<String> docTypes,
        OffsetDateTime startAt,
        OffsetDateTime endAt,
        String reason) {
    public ApprovalDelegationCommand {
        docTypes = docTypes == null ? null : List.copyOf(docTypes);
    }
}
