package com.plant.eam.iam.api;

import java.time.OffsetDateTime;

/** 聚合数据不含身份；调用方必须校验运维统计权限。 */
public interface IamUsageApi {
    LoginCounts loginCounts(OffsetDateTime from, OffsetDateTime to);

    record LoginCounts(long activeUsers, long loggedInUsers, Double loginRate) {}
}
