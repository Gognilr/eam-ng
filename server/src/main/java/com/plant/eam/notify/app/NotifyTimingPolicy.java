package com.plant.eam.notify.app;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.module.NotifyCategory;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.notify.domain.NotifyErrors;
import java.time.Clock;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class NotifyTimingPolicy {
    private final ParamApi parameters;
    private final ObjectMapper mapper;
    private final Clock clock;

    NotifyTimingPolicy(ParamApi parameters, ObjectMapper mapper, Clock clock) {
        this.parameters = parameters;
        this.mapper = mapper;
        this.clock = clock;
    }

    OffsetDateTime scheduledAt(NotifyCategory category, String frequency, boolean respectQuiet) {
        Policy policy = policy();
        ZonedDateTime now = clock.instant().atZone(policy.zone());
        if (category == NotifyCategory.URGENT) return now.toOffsetDateTime();
        if ("DAILY_DIGEST".equals(frequency)) {
            if (isQuiet(policy.digestTime(), policy))
                throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
            var date =
                    now.toLocalTime().isBefore(policy.digestTime())
                            ? now.toLocalDate()
                            : now.toLocalDate().plusDays(1);
            ZonedDateTime digest = date.atTime(policy.digestTime()).atZone(policy.zone());
            return digest.toOffsetDateTime();
        }
        if (respectQuiet && isQuiet(now.toLocalTime(), policy)) {
            var date =
                    !policy.quietStart().isBefore(policy.quietEnd())
                                    && !now.toLocalTime().isBefore(policy.quietStart())
                            ? now.toLocalDate().plusDays(1)
                            : now.toLocalDate();
            return date.atTime(policy.quietEnd()).atZone(policy.zone()).toOffsetDateTime();
        }
        return now.toOffsetDateTime();
    }

    OffsetDateTime now() {
        return clock.instant().atOffset(policy().zone().getRules().getOffset(clock.instant()));
    }

    ZoneId zone() {
        return policy().zone();
    }

    private Policy policy() {
        try {
            JsonNode value = mapper.readTree(parameters.requiredValue("notify.digest"));
            return new Policy(
                    LocalTime.parse(required(value, "quietStart")),
                    LocalTime.parse(required(value, "quietEnd")),
                    LocalTime.parse(required(value, "dailyDigestTime")),
                    ZoneId.of(required(value, "timeZone")));
        } catch (RuntimeException exception) {
            if (exception instanceof BizException business) throw business;
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
    }

    private boolean isQuiet(LocalTime time, Policy policy) {
        if (policy.quietStart().isBefore(policy.quietEnd())) {
            return !time.isBefore(policy.quietStart()) && time.isBefore(policy.quietEnd());
        }
        return !time.isBefore(policy.quietStart()) || time.isBefore(policy.quietEnd());
    }

    private String required(JsonNode value, String key) {
        JsonNode node = value.get(key);
        if (node == null || !node.isTextual() || node.asString().isBlank()) {
            throw new BizException(NotifyErrors.INVALID_CONFIGURATION);
        }
        return node.asString();
    }

    private record Policy(
            LocalTime quietStart, LocalTime quietEnd, LocalTime digestTime, ZoneId zone) {}
}
