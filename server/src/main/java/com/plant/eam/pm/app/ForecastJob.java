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
public class ForecastJob {
    private final FeatureFlagApi flags;
    private final ConditionSeries source;
    private final ForecastLedger ledger;
    private final ForecastValidation validation;
    private final PmStore store;

    public ForecastJob(
            FeatureFlagApi flags,
            ConditionSeries source,
            ForecastLedger ledger,
            ForecastValidation validation,
            PmStore store) {
        this.flags = flags;
        this.source = source;
        this.ledger = ledger;
        this.validation = validation;
        this.store = store;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<ForecastJob> self;

    public void run() {
        if (!flags.enabled(ForecastValidation.FLAG)) return;
        var end = store.now().toInstant();
        var from = end.minus(Duration.ofDays(validation.settings().window()));
        RuntimeException failure = null;
        for (var equipment : source.equipment(from, end)) {
            try {
                if (!self.getObject().process(equipment)) break;
            } catch (RuntimeException error) {
                if (failure == null) failure = error;
            }
        }
        if (failure != null) throw failure;
    }

    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public boolean process(UUID equipment) {
        if (!validation.active()) return false;
        var config = validation.settings();
        var end = store.now().toInstant();
        var from = end.minus(Duration.ofDays(config.window()));
        for (var trace : source.series(equipment, from, end)) ledger.refresh(trace, config, end);
        return true;
    }
}
