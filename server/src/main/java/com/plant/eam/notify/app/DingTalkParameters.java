package com.plant.eam.notify.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.domain.NotifyErrors;
import java.time.Duration;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class DingTalkParameters {
    private final ParamApi parameters;
    private final ObjectMapper mapper;

    public DingTalkParameters(ParamApi parameters, ObjectMapper mapper) {
        this.parameters = parameters;
        this.mapper = mapper;
    }

    public Settings required() {
        try {
            JsonNode value = mapper.readTree(parameters.requiredValue("notify.dingtalk"));
            return new Settings(
                    Duration.ofSeconds(positive(value, "pollIntervalSeconds")),
                    Duration.ofMinutes(positive(value, "resultTimeoutMinutes")),
                    Duration.ofSeconds(positive(value, "httpTimeoutSeconds")));
        } catch (RuntimeException exception) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private static int positive(JsonNode value, String field) {
        JsonNode number = value.path(field);
        if (!number.isIntegralNumber() || !number.canConvertToInt() || number.intValue() <= 0)
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        return number.intValue();
    }

    public record Settings(Duration pollInterval, Duration resultTimeout, Duration httpTimeout) {}
}
