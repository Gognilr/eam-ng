package com.plant.eam.approval.infra.engine;

import com.plant.eam.approval.api.ApprovalFlowDefinition;
import com.plant.eam.approval.api.ApprovalFlowNodeDefinition;
import com.plant.eam.approval.api.ApprovalTransitionDefinition;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.dromara.warm.flow.core.dto.DefJson;
import org.dromara.warm.flow.core.dto.FlowParams;
import org.dromara.warm.flow.core.dto.NodeJson;
import org.dromara.warm.flow.core.dto.SkipJson;
import org.dromara.warm.flow.core.entity.Definition;
import org.dromara.warm.flow.core.entity.Instance;
import org.dromara.warm.flow.core.enums.CooperateType;
import org.dromara.warm.flow.core.enums.FlowStatus;
import org.dromara.warm.flow.core.enums.NodeType;
import org.dromara.warm.flow.core.enums.SkipType;
import org.dromara.warm.flow.core.enums.UserType;
import org.dromara.warm.flow.core.service.DefService;
import org.dromara.warm.flow.core.service.InsService;
import org.dromara.warm.flow.core.service.TaskService;
import org.dromara.warm.flow.core.service.UserService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Component
public class WarmFlowEngineAdapter implements ApprovalEnginePort {

    private final DefService defService;
    private final InsService insService;
    private final TaskService taskService;
    private final UserService userService;
    private final ObjectMapper objectMapper;

    public WarmFlowEngineAdapter(
            DefService defService,
            InsService insService,
            TaskService taskService,
            UserService userService,
            ObjectMapper objectMapper) {
        this.defService = defService;
        this.insService = insService;
        this.taskService = taskService;
        this.userService = userService;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public EngineDefinitionRef deploy(ApprovalFlowDefinition flow, int version) {
        try {
            List<NodeJson> nodes = new java.util.ArrayList<>();
            ApprovalFlowNodeDefinition entry =
                    flow.nodes().stream()
                            .filter(node -> node.nodeCode().equals(flow.entryNodeCode()))
                            .findFirst()
                            .orElseThrow();
            nodes.add(
                    node(
                            NodeType.START.getKey(),
                            "start",
                            "开始",
                            List.of(
                                    edge(
                                            "start",
                                            entry.nodeCode(),
                                            objectMapper.createObjectNode().put("always", true),
                                            flow.docType())),
                            "0",
                            Map.of()));
            for (ApprovalFlowNodeDefinition approvalNode : flow.nodes()) {
                List<SkipJson> edges =
                        approvalNode.transitions().stream()
                                .map(transition -> edge(approvalNode, transition, flow.docType()))
                                .collect(
                                        java.util.stream.Collectors.toCollection(
                                                java.util.ArrayList::new));
                edges.add(rejectEdge(approvalNode.nodeCode(), flow.docType()));
                Map<String, Object> extension =
                        objectMapper.convertValue(
                                approvalNode, new TypeReference<Map<String, Object>>() {});
                nodes.add(
                        node(
                                NodeType.BETWEEN.getKey(),
                                approvalNode.nodeCode(),
                                approvalNode.nodeName(),
                                edges,
                                ratio(approvalNode.multiMode()),
                                extension));
            }
            nodes.add(node(NodeType.END.getKey(), "end", "结束", List.of(), "0", Map.of()));
            DefJson definition =
                    new DefJson()
                            .setFlowCode(flow.flowCode())
                            .setFlowName(flow.name())
                            .setVersion(Integer.toString(version))
                            .setModelValue("CLASSICS")
                            .setNodeList(nodes);
            defService.saveDef(definition, false);
            Definition candidate =
                    defService.getByFlowCode(flow.flowCode()).stream()
                            .filter(value -> Integer.toString(version).equals(value.getVersion()))
                            .findFirst()
                            .orElseThrow();
            if (!defService.publish(candidate.getId())) {
                throw new IllegalStateException("发布审批流程失败");
            }
            Definition published = defService.getPublishByFlowCode(flow.flowCode());
            return new EngineDefinitionRef(
                    published.getId().toString(), Integer.parseInt(published.getVersion()));
        } catch (Exception exception) {
            throw new IllegalStateException("部署审批流程失败", exception);
        }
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
            String flowCode,
            UUID businessId,
            UUID operatorId,
            List<UUID> initialApproverIds,
            Map<String, Object> facts) {
        String[] nextHandlers =
                initialApproverIds.stream().map(UUID::toString).toArray(String[]::new);
        Instance instance =
                insService.start(
                        businessId.toString(),
                        FlowParams.build()
                                .flowCode(flowCode)
                                .handler(operatorId.toString())
                                .variable(facts)
                                .nextHandler(nextHandlers));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    @Override
    @Transactional(readOnly = true)
    public List<EngineTaskRef> tasks(String instanceId) {
        List<EngineTaskRef> result = new java.util.ArrayList<>();
        for (org.dromara.warm.flow.core.entity.Task task :
                taskService.getByInsId(Long.parseLong(instanceId))) {
            for (org.dromara.warm.flow.core.entity.User user :
                    userService.listByAssociatedAndTypes(
                            task.getId(), UserType.APPROVAL.getKey(), UserType.TRANSFER.getKey())) {
                result.add(
                        new EngineTaskRef(
                                task.getId().toString(),
                                task.getNodeCode(),
                                task.getNodeName(),
                                UUID.fromString(user.getProcessedBy())));
            }
        }
        return List.copyOf(result);
    }

    @Override
    @Transactional
    public EngineInstanceRef approve(
            String taskId,
            UUID operatorId,
            String opinion,
            List<UUID> nextApproverIds,
            Map<String, Object> facts) {
        String[] nextHandlers = nextApproverIds.stream().map(UUID::toString).toArray(String[]::new);
        Instance instance =
                taskService.skip(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .skipType(SkipType.PASS.getKey())
                                .message(opinion)
                                .variable(facts)
                                .handler(operatorId.toString())
                                .permissionFlag(List.of(operatorId.toString()))
                                .nextHandler(nextHandlers));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    @Override
    @Transactional
    public EngineInstanceRef reject(
            String taskId, UUID operatorId, String opinion, Map<String, Object> facts) {
        Instance instance =
                taskService.skip(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .skipType(SkipType.REJECT.getKey())
                                .message(opinion)
                                .variable(facts)
                                .handler(operatorId.toString())
                                .permissionFlag(List.of(operatorId.toString())));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    @Override
    @Transactional
    public EngineInstanceRef returnTo(
            String taskId,
            UUID operatorId,
            String targetNodeCode,
            String opinion,
            List<UUID> nextApproverIds,
            Map<String, Object> facts) {
        String[] handlers = nextApproverIds.stream().map(UUID::toString).toArray(String[]::new);
        Instance instance =
                taskService.skip(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .nodeCode(targetNodeCode)
                                .skipType(SkipType.REJECT.getKey())
                                .flowStatus(FlowStatus.TASK_BACK.getKey())
                                .message(opinion)
                                .variable(facts)
                                .handler(operatorId.toString())
                                .permissionFlag(List.of(operatorId.toString()))
                                .nextHandler(handlers));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    @Override
    @Transactional
    public void transfer(String taskId, UUID operatorId, UUID toUserId, String opinion) {
        boolean changed =
                taskService.transfer(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .handler(operatorId.toString())
                                .permissionFlag(List.of(operatorId.toString()))
                                .addHandlers(List.of(toUserId.toString()))
                                .message(opinion));
        if (!changed) throw new IllegalStateException("转办审批任务失败");
    }

    @Override
    @Transactional
    public void addSign(
            String taskId, UUID operatorId, List<UUID> userIds, boolean before, String opinion) {
        boolean changed =
                taskService.addSignature(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .handler(operatorId.toString())
                                .permissionFlag(List.of(operatorId.toString()))
                                .addHandlers(userIds.stream().map(UUID::toString).toList())
                                .nextHandlerAppend(!before)
                                .message(opinion));
        if (!changed) throw new IllegalStateException("审批任务加签失败");
    }

    @Override
    @Transactional
    public EngineInstanceRef terminate(String taskId, UUID operatorId, String reason) {
        Instance instance =
                taskService.termination(
                        Long.parseLong(taskId),
                        FlowParams.build()
                                .handler(operatorId.toString())
                                .permissionFlag(List.of(operatorId.toString()))
                                .message(reason)
                                .flowStatus(FlowStatus.CANCEL.getKey()));
        return new EngineInstanceRef(instance.getId().toString(), instance.getFlowStatus());
    }

    @Override
    @Transactional
    public EngineInstanceRef revoke(String instanceId, UUID operatorId, String reason) {
        Instance instance =
                taskService.revoke(
                        Long.parseLong(instanceId),
                        FlowParams.build()
                                .handler(operatorId.toString())
                                .message(reason)
                                .flowStatus(FlowStatus.CANCEL.getKey()));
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

    private static NodeJson node(
            int type,
            String code,
            String name,
            List<SkipJson> skips,
            String ratio,
            Map<String, Object> extension) {
        return new NodeJson()
                .setNodeType(type)
                .setNodeCode(code)
                .setNodeName(name)
                .setVersion("1")
                .setNodeRatio(ratio)
                .setExtMap(extension)
                .setSkipList(skips);
    }

    private SkipJson edge(
            ApprovalFlowNodeDefinition node,
            ApprovalTransitionDefinition transition,
            String docType) {
        return edge(node.nodeCode(), transition.nextNodeCode(), transition.condition(), docType);
    }

    private SkipJson edge(
            String current,
            String next,
            tools.jackson.databind.JsonNode condition,
            String docType) {
        tools.jackson.databind.node.ObjectNode expression = objectMapper.createObjectNode();
        expression.put("docType", docType);
        expression.set("condition", condition);
        return new SkipJson()
                .setNowNodeCode(current)
                .setNextNodeCode(next)
                .setSkipName(next)
                .setSkipType(SkipType.PASS.getKey())
                .setSkipCondition("EAM_JSON@@" + expression);
    }

    private SkipJson rejectEdge(String currentNodeCode, String docType) {
        tools.jackson.databind.node.ObjectNode expression = objectMapper.createObjectNode();
        expression.put("docType", docType);
        expression.set("condition", objectMapper.createObjectNode().put("always", true));
        return new SkipJson()
                .setNowNodeCode(currentNodeCode)
                .setNextNodeCode("end")
                .setSkipName("驳回")
                .setSkipType(SkipType.REJECT.getKey())
                .setSkipCondition("EAM_JSON@@" + expression);
    }

    private String ratio(String multiMode) {
        return switch (multiMode) {
            case "ALL" -> "100";
            case "SEQUENTIAL" -> CooperateType.SEQUENCE;
            default -> "0";
        };
    }

    private static SkipJson edge(String current, String next) {
        return new SkipJson()
                .setNowNodeCode(current)
                .setNextNodeCode(next)
                .setSkipName("通过")
                .setSkipType("PASS");
    }
}
