package com.plant.eam.approval.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public record StartApproval(
        String docType,
        UUID docId,
        String docNo,
        String title,
        String gateCode,
        String flowCode,
        Map<String, Object> facts,
        UUID applicantUserId) {

    public StartApproval {
        facts = facts == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(facts));
    }
}
