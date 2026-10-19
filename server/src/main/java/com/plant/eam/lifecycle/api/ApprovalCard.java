package com.plant.eam.lifecycle.api;

import java.util.List;

public record ApprovalCard(List<ApprovalField> keyFields, List<ApprovalCheck> checks) {
    public ApprovalCard {
        keyFields = List.copyOf(keyFields);
        checks = List.copyOf(checks);
    }
}
