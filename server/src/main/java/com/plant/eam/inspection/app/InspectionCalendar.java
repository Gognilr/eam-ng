package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.PlanModel.*;
import static com.plant.eam.inspection.domain.InspectionErrors.*;
import static com.plant.eam.inspection.domain.InspectionWindows.*;

import com.plant.eam.asset.api.UnitOperationWindowApi;
import com.plant.eam.common.api.BizException;
import com.plant.eam.config.api.ParamApi;
import com.plant.eam.inspection.domain.InspectionWindows;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.schedule.api.ScheduleCalendar;

import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

@Component
class InspectionCalendar {
    private final InspectionWindows windows = new InspectionWindows(ScheduleCalendar::anchored);
    private final ParamApi params;
    private final ObjectMapper json;
    private final OrgQueryApi org;
    private final List<UnitOperationWindowApi> sources;

    InspectionCalendar(
            ParamApi params,
            ObjectMapper json,
            OrgQueryApi org,
            List<UnitOperationWindowApi> sources) {
        this.params = params;
        this.json = json;
        this.org = org;
        this.sources = sources;
    }

    record ShiftConfig(List<String> starts, Map<UUID, List<String>> overrides)
            implements com.plant.eam.inspection.api.InspectionModel.Strict {}

    record Window(OffsetDateTime start, UUID event) {}

    record Schedule(List<String> shifts, List<Window> windows) {}

    List<String> shifts(UUID owner) {
        var workshop = org.nearestWithType(owner, "WORKSHOP");
        String raw = params.requiredValue("inspection.shifts");
        try {
            var config = json.readValue(raw, ShiftConfig.class);
            if (config == null || config.overrides() == null) throw new BizException(SHIFTS);
            times(config.starts(), SHIFTS);
            for (var v : config.overrides().values()) times(v, SHIFTS);
            var values = workshop.map(w -> config.overrides().get(w.id())).orElse(config.starts());
            return times(values, SHIFTS).stream().map(LocalTime::toString).toList();
        } catch (RuntimeException e) {
            throw new BizException(SHIFTS);
        }
    }

    Schedule schedule(PlanDefinition d, OffsetDateTime since, OffsetDateTime until) {
        var f = d.frequency();
        var shifts =
                f.kind() == FrequencyKind.PER_SHIFT ? shifts(d.ownerOrgId()) : List.<String>of();
        var periods = windows.starts(d.validFrom(), d.validTo(), f, shifts, since, until);
        if (f.kind() != FrequencyKind.EVENT)
            return new Schedule(shifts, periods.stream().map(t -> new Window(t, null)).toList());
        if (d.unitId() == null) throw new BizException(FREQUENCY);
        if (!d.enabled()) return new Schedule(shifts, List.of());
        if (sources.size() != 1) throw new BizException(EVENT_SOURCE);
        var kind = UnitOperationWindowApi.Kind.valueOf(f.event().name());
        var unique = new TreeMap<OffsetDateTime, UUID>(OffsetDateTime.timeLineOrder());
        var seen = new HashMap<UUID, Instant>();
        for (var event : sources.getFirst().registered(d.unitId(), kind, since, until)) {
            if (event == null
                    || event.registrationId() == null
                    || !d.unitId().equals(event.unitId())
                    || event.kind() != kind
                    || event.windowStart() == null) throw new BizException(EVENT_SOURCE);
            var start = event.windowStart().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
            if (start.isBefore(since)
                    || !start.isBefore(until)
                    || !valid(d.validFrom(), d.validTo(), start)) continue;
            var previous = seen.putIfAbsent(event.registrationId(), start.toInstant());
            if (previous != null && !previous.equals(start.toInstant()))
                throw new BizException(EVENT_SOURCE);
            unique.merge(start, event.registrationId(), (a, b) -> a.compareTo(b) < 0 ? a : b);
        }
        return new Schedule(
                shifts,
                unique.entrySet().stream().map(e -> new Window(e.getKey(), e.getValue())).toList());
    }
}
