package com.plant.eam.approval.infra.engine;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 审批引擎适配边界；approval.app 不直接依赖 Warm-Flow 类型。 */
public interface ApprovalEnginePort {
    EngineDefinitionRef deployOneNodeFlow(
            String flowCode, String flowName, int version, String nodeCode, String nodeName);

    EngineInstanceRef start(
            String flowCode, UUID businessId, UUID approverUserId, Map<String, Object> facts);

    List<EngineTaskRef> tasks(String instanceId);

    EngineInstanceRef approve(String taskId, UUID operatorId, String opinion);
}
