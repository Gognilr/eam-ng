package com.plant.eam.maint.app;

import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import com.plant.eam.maint.api.WorkOrderApi;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
class WorkSummary implements DocSummaryProvider {
    private final ObjectProvider<WorkOrderApi> orders;

    WorkSummary(ObjectProvider<WorkOrderApi> orders) {
        this.orders = orders;
    }

    public String docType() {
        return "WO";
    }

    public DocSummary summary(UUID id) {
        var w = orders.getObject().visible(id).orElseThrow(WorkOrderService::absent);
        return new DocSummary(
                w.docNo(),
                com.plant.eam.maint.MaintModuleDescriptor.DISPLAY_NAME,
                w.status(),
                null,
                null,
                "/maint/work-orders/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        return new ApprovalCard(List.of(new ApprovalField("工单编号", summary(id).docNo())), List.of());
    }
}
