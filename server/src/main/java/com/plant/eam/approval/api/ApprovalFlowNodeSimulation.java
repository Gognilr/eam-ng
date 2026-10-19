package com.plant.eam.approval.api;

import com.plant.eam.iam.api.UserRef;
import java.util.List;

public record ApprovalFlowNodeSimulation(
        String nodeCode,
        String nodeName,
        List<UserRef> approvers,
        boolean nodeFallbackUsed,
        boolean administratorFallbackUsed,
        String nextNodeCode) {
    public ApprovalFlowNodeSimulation {
        approvers = List.copyOf(approvers);
    }
}
