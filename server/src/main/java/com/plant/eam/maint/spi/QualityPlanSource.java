package com.plant.eam.maint.spi;

import com.plant.eam.maint.spi.WorkEvidence.Reference;
import java.util.*;

/** Q-664 规程责任方提供有序完整清单。签认须核本单本轮、步骤、实测值、结论及原签名。 */
public interface QualityPlanSource {
    record Point(UUID id, String kind, String title, boolean measurementRequired) {}

    record Plan(UUID order, UUID equipment, UUID round, Reference reference, List<Point> points) {}

    record Decision(UUID actor, String result, String measurement, Reference reference) {}

    Optional<Plan> current(UUID order, UUID equipment, UUID round);

    Optional<Decision> verified(Plan plan, Point point);
}
