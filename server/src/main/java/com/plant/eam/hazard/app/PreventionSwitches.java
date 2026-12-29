package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.approval.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

import com.plant.eam.feature.api.ModuleImpactItem;
import com.plant.eam.feature.api.ModuleToggled;
import com.plant.eam.feature.spi.ModuleToggleImpactProvider;
import com.plant.eam.inspection.api.RiskCheckPlanApi;

@Component
class PreventionSwitches {
    // B08：子功能通过各自的影响说明接入平台，不变更普通隐患和巡检的权限。
    @Component
    static final class RiskImpact implements ModuleToggleImpactProvider {
        public String moduleCode() { return PreventionStore.RISK; }

        public List<ModuleImpactItem> impacts() {
            return List.of(new ModuleImpactItem("RISK_PLANS", "仅联动风险排查计划，保留普通计划与人工暂停", 0));
        }

        public String blocker(boolean enable, int version, UUID actor) {
            return null;
        }
    }

    @Component
    static final class RatingImpact implements ModuleToggleImpactProvider {
        public String moduleCode() { return PreventionStore.ACT; }

        public List<ModuleImpactItem> impacts() {
            return List.of(new ModuleImpactItem("ACT_LEDGER", "随手拍和隐患治理继续办理，重新启用不追补积分", 0));
        }

        public String blocker(boolean enable, int version, UUID actor) {
            return null;
        }
    }

    private final ModuleStatusApi modules;
    private final RiskCheckPlanApi plans;
    PreventionSwitches(ModuleStatusApi modules,RiskCheckPlanApi plans){this.modules=modules;this.plans=plans;}
    @EventListener
    @Transactional(propagation=Propagation.MANDATORY)
    public void changed(ModuleToggled event){
        if("hazard.risk".equals(event.moduleCode())&&modules.isEnabled(event.moduleCode())==event.enabled())
            plans.pauseRisk(!event.enabled(),event.operatorId());
    }
}
