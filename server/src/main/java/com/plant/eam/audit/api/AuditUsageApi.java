package com.plant.eam.audit.api;

import java.time.OffsetDateTime;
import java.util.List;

/** 只汇总操作审计次数，非全部页面点击；调用方校验运维统计权限。 */
public interface AuditUsageApi {
    List<OperationCount> operationCounts(OffsetDateTime from, OffsetDateTime to);

    record OperationCount(String moduleCode, String action, long count) {}
}
