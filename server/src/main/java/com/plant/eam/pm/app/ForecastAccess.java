package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.inspection.api.ConditionSeries;
import com.plant.eam.inspection.api.ConditionSeries.*;
import com.plant.eam.pm.domain.ForecastMath.*;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class ForecastAccess {
    private static final int REASON_LENGTH = 500;

    private final PmStore store;
    private final ConditionSeries source;
    private final ForecastPeople people;

    public ForecastAccess(PmStore store, ConditionSeries source, ForecastPeople people) {
        this.store = store;
        this.source = source;
        this.people = people;
    }

    public boolean visible(UUID id, Trace trace, boolean write) {
        var actor = store.require("forecast:view");
        return store.allows(actor, "FORECAST", id, ForecastLedger.owner(trace), write)
                && source.visible(trace);
    }

    public List<String> actions(UUID id, Trace trace) {
        var actor = store.require("forecast:view");
        if (!store.has(actor, "forecast:handle")
                || !visible(id, trace, true)
                || !people.engineer(trace)) return List.of();
        var actions = new ArrayList<String>();
        actions.add("dismiss");
        if (store.has(actor, "backlog:edit")
                && store.has(actor, "backlog:view")
                && store.allows(actor, "BACKLOG", null, ForecastLedger.owner(trace), true))
            actions.add("backlog");
        if (store.has(actor, "due:generate") && store.orderRights(actor)) actions.add("order");
        return actions;
    }

    public static void checkAction(
            String action, boolean open, int version, int expected, String reason) {
        expect(open && expected == version);
        check(Set.of("order", "backlog", "dismiss").contains(action));
        if ("dismiss".equals(action))
            check(reason != null && !reason.isBlank() && reason.length() <= REASON_LENGTH);
    }
}
