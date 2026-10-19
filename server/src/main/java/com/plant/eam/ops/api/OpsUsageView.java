package com.plant.eam.ops.api;

import com.plant.eam.audit.api.AuditUsageApi;
import com.plant.eam.iam.api.IamUsageApi;
import java.time.OffsetDateTime;
import java.util.List;

public record OpsUsageView(
        OffsetDateTime from,
        OffsetDateTime to,
        IamUsageApi.LoginCounts login,
        List<AuditUsageApi.OperationCount> operations,
        List<Metric> businessMetrics) {
    public record Metric(
            String code,
            boolean available,
            @com.fasterxml.jackson.annotation.JsonInclude(
                            com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
                    Double value) {}
}
