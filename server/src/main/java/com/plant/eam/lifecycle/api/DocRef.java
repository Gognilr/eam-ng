package com.plant.eam.lifecycle.api;

import java.util.UUID;

public record DocRef(String docType, UUID docId, String docNo) {
    public DocRef {
        if (docType == null || docType.isBlank() || docId == null) {
            throw new IllegalArgumentException("单据类型和编号不能为空");
        }
    }
}
