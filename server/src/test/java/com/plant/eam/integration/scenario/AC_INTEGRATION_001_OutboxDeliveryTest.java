package com.plant.eam.integration.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.plant.eam.common.security.MaintenanceGate;
import com.plant.eam.integration.api.IntegrationEnqueueCommand;
import com.plant.eam.integration.app.IntegrationConfigurationService;
import com.plant.eam.integration.app.IntegrationOutboxService;
import com.plant.eam.integration.support.IntegrationTestConfiguration;
import com.plant.eam.integration.support.IntegrationTestConfiguration.Attempt;
import com.plant.eam.integration.support.IntegrationTestConfiguration.IntegrationDeliveryFixtures;
import com.plant.eam.schedule.api.ScheduleOperationsApi;
import com.plant.eam.support.DemoIntegrationTest;
import com.plant.eam.support.DemoScenarioSupport;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.node.ObjectNode;

@DemoIntegrationTest
@Import(IntegrationTestConfiguration.class)
class AC_INTEGRATION_001_OutboxDeliveryTest extends DemoScenarioSupport {

    @Autowired private IntegrationOutboxService outboxService;
    @Autowired private IntegrationConfigurationService configurationService;
    @Autowired private IntegrationDeliveryFixtures fixtures;
    @Autowired private MaintenanceGate maintenanceGate;
    @Autowired private ScheduleOperationsApi schedule;

    @BeforeEach
    void isolateDirectDelivery() throws InterruptedException {
        schedule.pauseForMaintenance();
        assertThat(maintenanceGate.beginDraining()).isTrue();
        maintenanceGate.awaitQuiescent();
    }

    @AfterEach
    void restoreBackgroundAdmission() {
        maintenanceGate.open();
        schedule.resumeAfterMaintenance();
    }

    @Test
    @DisplayName("AC-INTEGRATION-001 同一业务键严格顺序投递，重试、熔断和死信按配置执行")
    void deliveryOrderingRetriesBreaksAndDeadLetters() {
        resetAccessControl();
        fixtures.clear();
        UUID first = enqueue("ORDERED_SCENARIO", "same-key", 1);
        UUID second = enqueue("ORDERED_SCENARIO", "same-key", 2);

        assertThat(outboxService.deliverPending()).isEqualTo(1);
        assertThat(outboxService.deliverPending()).isZero();
        assertThat(fixtures.attempts()).extracting(Attempt::messageId).containsExactly(first);
        assertThat(outboxStatus(first)).isEqualTo("FAILED");

        makeEligible(first);
        makeEligible(second);
        assertThat(outboxService.deliverPending()).isEqualTo(2);
        assertThat(fixtures.attempts())
                .extracting(Attempt::messageId)
                .containsExactly(first, first, second);
        assertThat(outboxStatus(first)).isEqualTo("SENT");
        assertThat(outboxStatus(second)).isEqualTo("SENT");

        resetAccessControl();
        fixtures.clear();
        UUID failing = enqueue("FAIL_ALWAYS_SCENARIO", "dead-letter-key", 1);
        for (int attempt = 1; attempt <= 5; attempt++) {
            int retryAttempt = attempt;
            assertThat(outboxService.deliverPending())
                    .as(
                            () ->
                                    String.format(
                                            "重试轮次%s，状态%s，次数%s，下次资格%s，应用时钟%s",
                                            retryAttempt,
                                            integrationStatus(),
                                            outboxAttempts(failing),
                                            jdbcTemplate.queryForObject(
                                                    "select next_attempt_at from sys.itg_outbox where id = ?",
                                                    java.time.OffsetDateTime.class,
                                                    failing),
                                            clock.instant()))
                    .isEqualTo(1);
            assertThat(outboxAttempts(failing)).isEqualTo(attempt);
            if (attempt < 5) {
                makeEligible(failing);
            }
        }
        assertThat(integrationStatus()).isEqualTo("DOWN");
        assertThat(outboxService.deliverPending()).isZero();

        configurationService.test("ACCESS_CONTROL");
        assertThat(integrationStatus()).isEqualTo("OK");
        makeEligible(failing);
        assertThat(outboxService.deliverPending()).isEqualTo(1);
        makeEligible(failing);
        assertThat(outboxService.deliverPending()).isEqualTo(1);
        assertThat(outboxAttempts(failing)).isEqualTo(7);
        assertThat(outboxStatus(failing)).isEqualTo("DEAD");
    }

    private UUID enqueue(String type, String businessKey, int sequence) {
        ObjectNode payload = objectMapper.createObjectNode().put("sequence", sequence);
        return outboxService.enqueue(
                new IntegrationEnqueueCommand(
                        "ACCESS_CONTROL", type, businessKey, payload, null, null));
    }

    private void resetAccessControl() {
        jdbcTemplate.update(
                "update sys.itg_config set enabled = true, mode = 'ICC_API', status = 'OK', consecutive_failures = 0, version = version + 1 where code = 'ACCESS_CONTROL'");
    }

    private void makeEligible(UUID id) {
        jdbcTemplate.update(
                "update sys.itg_outbox set next_attempt_at = ? where id = ?",
                java.time.OffsetDateTime.now(clock),
                id);
    }

    private String outboxStatus(UUID id) {
        return jdbcTemplate.queryForObject(
                "select status from sys.itg_outbox where id = ?", String.class, id);
    }

    private int outboxAttempts(UUID id) {
        return jdbcTemplate.queryForObject(
                "select attempts from sys.itg_outbox where id = ?", Integer.class, id);
    }

    private String integrationStatus() {
        return jdbcTemplate.queryForObject(
                "select status from sys.itg_config where code = 'ACCESS_CONTROL'", String.class);
    }
}
