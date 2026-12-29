package com.plant.eam.inspection.api;

import java.util.*;
import com.plant.eam.inspection.api.ExecutionModel.InspectionReading;
import com.plant.eam.inspection.api.PlanModel.PlanDefinition;

public interface RiskCheckPlanApi {
    UUID upsertRiskCheckPlan(UUID measure,UUID prior,UUID equipment,UUID item,String content,PlanDefinition plan);
    List<InspectionReading> records(UUID measure,UUID plan);
    void pauseRisk(boolean disabled,UUID operator);
}
