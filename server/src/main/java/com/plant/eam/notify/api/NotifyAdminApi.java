package com.plant.eam.notify.api;

import com.plant.eam.common.module.ModuleNotifyEventDef;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface NotifyAdminApi {
    List<ModuleNotifyEventDef> events();

    List<NotifyRuleView> rules();

    List<NotifyTemplateView> templates();

    NotifyTemplateView saveTemplate(NotifyTemplateCommand command);

    UUID saveRule(NotifyRuleCommand command);

    void testRule(UUID ruleId, Map<String, Object> variables);

    NotifyStats stats();
}
