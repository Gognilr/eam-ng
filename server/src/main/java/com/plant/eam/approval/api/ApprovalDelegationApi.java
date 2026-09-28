package com.plant.eam.approval.api;

import java.util.List;
import java.util.UUID;

public interface ApprovalDelegationApi {
    List<ApprovalDelegationView> listMine();

    ApprovalDelegationView create(ApprovalDelegationCommand command);

    ApprovalDelegationView update(
            UUID id, long expectedVersion, ApprovalDelegationCommand command, boolean cancelled);
}
