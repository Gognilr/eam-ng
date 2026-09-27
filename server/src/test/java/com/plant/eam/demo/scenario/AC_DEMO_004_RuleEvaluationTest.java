package com.plant.eam.demo.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.plant.eam.rule.domain.RuleRowDefinition;
import com.plant.eam.rule.domain.RuleSetValidator;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
class AC_DEMO_004_RuleEvaluationTest extends DemoScenarioSupport {

    private final RuleSetValidator ruleSetValidator = new RuleSetValidator();

    @Test
    @DisplayName("AC-DEMO-004 规则求值留痕并拒绝缺少兜底行的版本发布")
    void configuredFlowIsEvaluatedAndFallbackIsRequired() throws Exception {
        DemoUsers users = createDemoUsers();
        MockHttpSession author = login(users.authorUsername(), users.authorPassword());
        var docId = createRequest(users, author);
        submit(author, docId);

        assertThat(
                        jdbcTemplate.queryForObject(
                                "select rule_versions ->> 'DEMO_APPROVAL_FLOW' from demo.demo_request where id = ?",
                                String.class,
                                docId))
                .isNotBlank();
        assertThat(
                        jdbcTemplate.queryForObject(
                                "select count(*) from sys.rule_decision_log where doc_type = 'DEMO_REQ' and doc_id = ?",
                                Integer.class,
                                docId))
                .isEqualTo(1);

        RuleRowDefinition withoutFallback =
                new RuleRowDefinition(
                        UUID.randomUUID(),
                        1,
                        Map.of("status", "DRAFT"),
                        Map.of("flowCode", "DEMO_SINGLE_APPROVAL"));
        assertThatThrownBy(
                        () ->
                                ruleSetValidator.requireFallback(
                                        List.of(withoutFallback), List.of("flowCode")))
                .hasMessageContaining("兜底");
    }
}
