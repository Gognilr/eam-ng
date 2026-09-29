package com.plant.eam.integration.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.integration.domain.IntegrationErrors;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class IntegrationParameterService {

    private final ParamApi paramApi;
    private final ObjectMapper objectMapper;

    IntegrationParameterService(ParamApi paramApi, ObjectMapper objectMapper) {
        this.paramApi = paramApi;
        this.objectMapper = objectMapper;
    }

    List<Integer> retryIntervalsMinutes() {
        try {
            JsonNode values =
                    objectMapper.readTree(
                            paramApi.requiredValue("integration.retry-intervals-minutes"));
            if (values == null || !values.isArray() || values.isEmpty()) {
                throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
            }
            List<Integer> intervals = new ArrayList<>();
            for (JsonNode value : values) {
                if (!value.canConvertToInt() || value.intValue() <= 0) {
                    throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
                }
                intervals.add(value.intValue());
            }
            return List.copyOf(intervals);
        } catch (JacksonException exception) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
    }

    int breakerFailureThreshold() {
        return positiveInteger("integration.breaker-failure-threshold");
    }

    int sendingLeaseMinutes() {
        return positiveInteger("integration.sending-lease-minutes");
    }

    int generateAheadDays() {
        return positiveInteger("pm.generate-ahead-days");
    }

    private int positiveInteger(String code) {
        int value = paramApi.requiredInteger(code);
        if (value <= 0) {
            throw new BizException(IntegrationErrors.CONFIGURATION_INVALID);
        }
        return value;
    }
}
