package com.plant.eam.inspection.api;

import com.plant.eam.inspection.api.ExecutionModel.InspectionReading;
import com.plant.eam.inspection.api.PlanModel.PlanDefinition;
import java.util.*;

public interface RiskCheckPlanApi {
    UUID upsertRiskCheckPlan(
            UUID measure,
            UUID prior,
            UUID equipment,
            UUID item,
            String content,
            PlanDefinition plan);

    List<InspectionReading> records(UUID measure, UUID plan);

    void pauseRisk(boolean disabled, UUID operator);
}
