package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-MAINT-012 建议转项的原评估与继续办理")
class AC_MAINT_012_ProjectBoundaryTest extends MaintFixture {
    @Test
    @DisplayName("AC-MAINT-012 继续维修只能引用当前正式评估，过期版本、改价和重放不得再次推进")
    void continueOriginal() throws Exception {
        setupActor();
        configure();
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        false,
                        "EVALUATION",
                        true,
                        "APPROVAL",
                        false,
                        "ACCEPTANCE",
                        true));
        publish("MAINT_PROJECT_BOUNDARY", Map.of("action", "PROMPT"));
        var id = draft();
        facts(id, 0);
        ok(id, "submit", 2, Map.of());
        var assessed =
                ok(
                        id,
                        "evaluate",
                        3,
                        Map.of("estCostTotal", 125000, "estimatedHours", 3, "repairMode", "SELF"));
        assertThat(assessed.path("status").asText()).isEqualTo("PENDING_EVALUATION");
        assertThat(assessed.path("blockedReason").asText()).contains("建议转为工程项目");
        var reason = Map.<String, Object>of("reason", "核对原范围后继续维修");
        act(id, "continue-evaluation", 3, reason).andExpect(status().isConflict());
        act(id, "continue-evaluation", 4, Map.of("reason", "改价", "estCostTotal", 0))
                .andExpect(status().isBadRequest());
        var result = ok(id, "continue-evaluation", 4, reason);
        assertThat(result.path("status").asText()).isEqualTo("PENDING_DISPATCH");
        assertThat(result.path("estCostTotal").asInt()).isEqualTo(125000);
        act(id, "continue-evaluation", 4, reason).andExpect(status().isConflict());
    }
}
