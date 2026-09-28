package com.plant.eam.approval.api;

import com.plant.eam.iam.api.UserOptionRef;
import java.util.List;
import java.util.UUID;

/** Administrative approval operations exposed to the approval web adapter. */
public interface ApprovalAdminApi {
    List<UserOptionRef> userOptions();

    List<ApprovalStuckTaskView> stuckTasks();

    void reassign(UUID taskId, long expectedVersion, UUID toUserId, String reason);
}
