package com.plant.eam.approval.api;

import java.util.UUID;

/** 业务模块启动或办理审批时调用的接口。 */
public interface ApprovalService {
    UUID start(StartApproval command);

    void approve(UUID taskId, long expectedVersion, String opinion);
}
