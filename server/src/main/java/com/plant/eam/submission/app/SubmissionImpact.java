package com.plant.eam.submission.app;

import com.plant.eam.feature.api.ModuleImpactItem;
import com.plant.eam.feature.spi.ModuleToggleImpactProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
class SubmissionImpact implements ModuleToggleImpactProvider {
    private final ObjectProvider<LocalSubmission> service;

    SubmissionImpact(ObjectProvider<LocalSubmission> service) {
        this.service = service;
    }

    public String moduleCode() {
        return "submission";
    }

    public List<ModuleImpactItem> impacts() {
        return List.of(new ModuleImpactItem("LOCAL", "仅厂内模拟，关闭后暂停处理并保留发送记录和水位", 0));
    }

    public String blocker(boolean enable, int version, UUID actor) {
        return enable ? service.getObject().readiness() : null;
    }
}
