package com.plant.eam.lifecycle.spi;

import com.plant.eam.lifecycle.api.ApprovalCard;
import com.plant.eam.lifecycle.api.DocSummary;
import java.util.UUID;

public interface DocSummaryProvider {
    String docType();

    DocSummary summary(UUID docId);

    ApprovalCard approvalCard(UUID docId);
}
