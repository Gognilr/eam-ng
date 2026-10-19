package com.plant.eam.approval.api;

import java.util.List;

public record ApprovalFlowSimulation(String flowCode, List<ApprovalFlowNodeSimulation> nodes) {
    public ApprovalFlowSimulation {
        nodes = List.copyOf(nodes);
    }
}
