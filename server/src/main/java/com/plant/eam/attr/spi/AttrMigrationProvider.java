package com.plant.eam.attr.spi;

import java.util.UUID;

/** 属性值的查询和写入由数据归属模块负责。 */
public interface AttrMigrationProvider {
    String targetKind();

    MigrationImpact preview(MigrationPlan plan, UUID actorId);

    void migrate(MigrationPlan plan, UUID actorId);
}
