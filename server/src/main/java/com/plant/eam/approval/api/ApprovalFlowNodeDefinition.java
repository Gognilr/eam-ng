package com.plant.eam.approval.api;

import java.util.List;

public record ApprovalFlowNodeDefinition(
        String nodeCode,
        String nodeName,
        List<ApproverStrategyDefinition> approvers,
        List<ApproverStrategyDefinition> fallback,
        String multiMode,
        Boolean excludeApplicant,
        Boolean allowAddSign,
        Boolean allowTransfer,
        String returnTargets,
        Integer timeoutMinutes,
        Boolean signatureRequired,
        List<ApproverStrategyDefinition> cc,
        List<ApprovalTransitionDefinition> transitions) {

    public ApprovalFlowNodeDefinition {
        approvers = approvers == null ? List.of() : List.copyOf(approvers);
        fallback = fallback == null ? List.of() : List.copyOf(fallback);
        cc = cc == null ? List.of() : List.copyOf(cc);
        transitions = transitions == null ? List.of() : List.copyOf(transitions);
    }
}
