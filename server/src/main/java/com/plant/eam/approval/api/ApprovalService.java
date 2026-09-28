package com.plant.eam.approval.api;

import java.util.List;
import java.util.UUID;

/** 业务模块启动或办理审批时调用的接口。 */
public interface ApprovalService {
    UUID start(StartApproval command);

    void approve(UUID taskId, long expectedVersion, String opinion);

    void approve(UUID taskId, long expectedVersion, String opinion, String credential);

    void reject(UUID taskId, long expectedVersion, String opinion);

    void returnTo(
            UUID taskId, long expectedVersion, String targetNodeCodeOrApplicant, String opinion);

    void transfer(UUID taskId, long expectedVersion, UUID toUserId, String opinion);

    void addSign(
            UUID taskId,
            long expectedVersion,
            List<UUID> userIds,
            AddSignPosition position,
            String opinion);

    void withdraw(UUID instanceId);

    void cancel(String docType, UUID docId, String reason);

    void urge(UUID instanceId);
}
