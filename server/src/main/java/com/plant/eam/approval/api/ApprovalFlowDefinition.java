package com.plant.eam.approval.api;

import java.util.List;

public record ApprovalFlowDefinition(
        String flowCode,
        String name,
        String docType,
        String gateCode,
        String entryNodeCode,
        List<ApprovalFlowNodeDefinition> nodes) {

    public ApprovalFlowDefinition {
        nodes = nodes == null ? List.of() : List.copyOf(nodes);
    }
}
