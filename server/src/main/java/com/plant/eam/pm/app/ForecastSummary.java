package com.plant.eam.pm.app;

import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
class ForecastSummary implements DocSummaryProvider {
    private final ObjectProvider<ForecastDesk> forecasts;

    ForecastSummary(ObjectProvider<ForecastDesk> forecasts) {
        this.forecasts = forecasts;
    }

    public String docType() {
        return "PM_FORECAST";
    }

    public DocSummary summary(UUID id) {
        var row = forecasts.getObject().reference(id);
        if (row == null) return null;
        return new DocSummary(
                row.evidence().trace().key().code(),
                "状态预测",
                row.status(),
                null,
                null,
                "/pm/forecasts/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        var summary = summary(id);
        if (summary == null) throw PmStore.absent();
        return new ApprovalCard(List.of(new ApprovalField("检查项", summary.docNo())), List.of());
    }
}
