package com.plant.eam.approval.api;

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
        UUID applicantUserId,
        UUID approverUserId) {}
