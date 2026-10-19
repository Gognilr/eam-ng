package com.plant.eam.attr.api;

import com.plant.eam.attr.spi.MigrationPlan;
import java.util.UUID;

/** Q-523：只提供attr自有版本及真实后台任务回执，不替代归属模块完整WRITE校验。 */
public interface AttrMigrationDataApi {
    AttrMigrationDataRef require(MigrationPlan plan, UUID actorId, boolean execution);

    /** 执行方持有的真实回执在外层完成审计后复核；只允许同任务RUNNING或DONE。 */
    void verifyCompletion(MigrationPlan plan, AttrMigrationDataRef expected);
}
