package com.plant.eam.asset.api;

import com.plant.eam.common.PageResult;
import java.util.UUID;

/** B01第8节/Q-554：关键性维护权限与设备READ，读取保存的评估历史。 */
public interface CriticalityAssessmentApi {
    PageResult<CriticalityAssessmentRef> history(UUID equipmentId, int page, int size);
}
