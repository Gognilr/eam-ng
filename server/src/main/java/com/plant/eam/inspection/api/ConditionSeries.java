package com.plant.eam.inspection.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** 仅供预防维护调度和回测。任何用户回读必须另核全部原件。 */
public interface ConditionSeries {
    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastKey")
    record Key(
            UUID equipment,
            UUID installation,
            UUID item,
            int revision,
            String code,
            String point,
            String unit) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastSample")
    record Sample(
            UUID recordId,
            UUID taskId,
            UUID careUnit,
            Instant at,
            Instant received,
            BigDecimal value) {}

    @io.swagger.v3.oas.annotations.media.Schema(name = "ForecastTrace")
    record Trace(
            Key key,
            UUID owner,
            UUID unitId,
            String specialty,
            String domain,
            UUID location,
            String title,
            BigDecimal low,
            BigDecimal high,
            List<Sample> samples) {
        public Trace with(List<Sample> points) {
            return new Trace(
                    key,
                    owner,
                    unitId,
                    specialty,
                    domain,
                    location,
                    title,
                    low,
                    high,
                    List.copyOf(points));
        }
    }

    List<UUID> equipment(Instant from, Instant until);

    List<Trace> series(UUID equipment, Instant from, Instant until);

    boolean visible(Trace trace);

    boolean visibleForNotice(UUID actor, UUID person, Trace trace);
}
