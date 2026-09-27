package com.plant.eam.approval.infra.engine;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.dromara.warm.flow.core.dto.DefJson;
import org.dromara.warm.flow.core.dto.FlowParams;
import org.dromara.warm.flow.core.dto.NodeJson;
import org.dromara.warm.flow.core.dto.SkipJson;
import org.dromara.warm.flow.core.entity.Definition;
import org.dromara.warm.flow.core.entity.Instance;
import org.dromara.warm.flow.core.enums.SkipType;
import org.dromara.warm.flow.core.service.DefService;
import org.dromara.warm.flow.core.service.InsService;
import org.dromara.warm.flow.core.service.TaskService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class WarmFlowEngineAdapter implements ApprovalEnginePort {

    private final DefService defService;
    private final InsService insService;
    private final TaskService taskService;

    public WarmFlowEngineAdapter(
            DefService defService, InsService insService, TaskService taskService) {
        this.defService = defService;
        this.insService = insService;
        this.taskService = taskService;
    }

    @Override
    @Transactional
    public EngineDefinitionRef deployOneNodeFlow(
            String flowCode, String flowName, int version, String nodeCode, String nodeName) {
        Definition published = defService.getPublishByFlowCode(flowCode);
        if (published == null) {
            try {
                DefJson definition =
                        new DefJson()
                                .setFlowCode(flowCode)
                                .setFlowName(flowName)
                                .setVersion(Integer.toString(version))
                                .setModelValue("CLASSICS")
                                .setNodeList(
                                        List.of(
                                                node(0, "start", "开始", edge("start", nodeCode)),
                                                node(1, nodeCode, nodeName, edge(nodeCode, "end")),
                                                node(2, "end", "结束", null)));
                defService.saveDef(definition, false);
            } catch (Exception exception) {
                throw new IllegalStateException("部署审批流程失败", exception);
            }
            Definition candidate = defService.getByFlowCode(flowCode).getFirst();
            if (!defService.publish(candidate.getId())) {
                throw new IllegalStateException("发布审批流程失败");
            }
            published = defService.getPublishByFlowCode(flowCode);
        }
        return new EngineDefinitionRef(
                published.getId().toString(), Integer.parseInt(published.getVersion()));
    }

    @Override
    @Transactional
    public EngineInstanceRef start(
            String flowCode, UUID businessId, UUID approverUserId, Map<String, Object> facts) {
        Instance instance =
                insService.start(
                        businessId.toString(),
                        FlowParams.build()
                                .flowCode(flowCode)
                                .handler(approverUserId.toString())
                                .variable(facts));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    @Override
    @Transactional(readOnly = true)
    public List<EngineTaskRef> tasks(String instanceId) {
        return taskService.getByInsId(Long.parseLong(instanceId)).stream()
                .map(
                        task ->
                                new EngineTaskRef(
                                        task.getId().toString(),
                                        task.getNodeCode(),
                                        task.getNodeName()))
                .toList();
    }

    @Override
    @Transactional
    public EngineInstanceRef approve(String taskId, UUID operatorId, String opinion) {
        Instance instance =
                taskService.skip(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .skipType(SkipType.PASS.getKey())
                                .message(opinion)
                                .variable(Map.of())
                                .handler(operatorId.toString()));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    private static NodeJson node(int type, String code, String name, SkipJson skip) {
        NodeJson node =
                new NodeJson()
                        .setNodeType(type)
                        .setNodeCode(code)
                        .setNodeName(name)
                        .setVersion("1")
                        .setNodeRatio("0");
        return node.setSkipList(skip == null ? List.of() : List.of(skip));
    }

    private static SkipJson edge(String current, String next) {
        return new SkipJson()
                .setNowNodeCode(current)
                .setNextNodeCode(next)
                .setSkipName("通过")
                .setSkipType("PASS");
    }
}
