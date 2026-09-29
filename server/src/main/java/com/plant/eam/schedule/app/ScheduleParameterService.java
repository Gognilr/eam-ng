package com.plant.eam.schedule.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.schedule.domain.ScheduleErrors;
import org.springframework.stereotype.Component;

@Component
class ScheduleParameterService {

    private final ParamApi paramApi;

    ScheduleParameterService(ParamApi paramApi) {
        this.paramApi = paramApi;
    }

    int generateAheadDays() {
        int days = paramApi.requiredInteger("pm.generate-ahead-days");
        if (days <= 0) {
            throw new BizException(ScheduleErrors.RULE_INVALID);
        }
        return days;
    }
}
