package com.plant.eam.ops.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/** 升级验收使用的启动迁移快照；不包含数据库连接或诊断信息。 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record MigrationSnapshotView(
        String artifactVersion,
        String buildId,
        boolean validationSuccessful,
        List<Migration> migrations) {
    /** Flyway 的实际已应用迁移项；checksum 为 Flyway CRC32。 */
    public record Migration(String version, String script, Integer checksum, boolean success) {}
}
