package com.plant.eam.approval.infra.engine;

import com.plant.eam.approval.api.ApprovalFlowDefinition;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 审批引擎适配边界；approval.app 不直接依赖 Warm-Flow 类型。 */
public interface ApprovalEnginePort {
    EngineDefinitionRef deploy(ApprovalFlowDefinition definition, int version);

    EngineDefinitionRef deployOneNodeFlow(
            String flowCode, String flowName, int version, String nodeCode, String nodeName);

    EngineInstanceRef start(
            String flowCode,
            UUID businessId,
            UUID operatorId,
            List<UUID> initialApproverIds,
            Map<String, Object> facts);

    List<EngineTaskRef> tasks(String instanceId);

    EngineInstanceRef approve(
            String taskId,
            UUID operatorId,
            String opinion,
            List<UUID> nextApproverIds,
            Map<String, Object> facts);

    EngineInstanceRef reject(
            String taskId, UUID operatorId, String opinion, Map<String, Object> facts);

    EngineInstanceRef returnTo(
            String taskId,
            UUID operatorId,
            String targetNodeCode,
            String opinion,
            List<UUID> nextApproverIds,
            Map<String, Object> facts);

    void transfer(String taskId, UUID operatorId, UUID toUserId, String opinion);

    void addSign(
            String taskId, UUID operatorId, List<UUID> userIds, boolean before, String opinion);

    EngineInstanceRef terminate(String taskId, UUID operatorId, String reason);

    EngineInstanceRef revoke(String instanceId, UUID operatorId, String reason);
}
