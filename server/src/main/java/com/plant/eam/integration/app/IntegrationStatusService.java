package com.plant.eam.integration.app;

import com.plant.eam.integration.api.IntegrationStatusChanged;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class IntegrationStatusService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final IntegrationParameterService parameters;
    private final ApplicationEventPublisher eventPublisher;

    IntegrationStatusService(
            JdbcTemplate jdbcTemplate,
            Clock clock,
            IntegrationParameterService parameters,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
        this.parameters = parameters;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    void recordSuccess(String integrationCode) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        String previous = status(integrationCode);
        jdbcTemplate.update(
                "update sys.itg_config set status = 'OK', consecutive_failures = 0, last_success_at = ?, updated_at = ?, version = version + 1 where code = ?",
                now,
                now,
                integrationCode);
        publishIfChanged(integrationCode, previous, "OK", now);
    }

    @Transactional
    void recordFailure(String integrationCode) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        String previous = status(integrationCode);
        jdbcTemplate.update(
                "update sys.itg_config set consecutive_failures = consecutive_failures + 1, status = case when consecutive_failures + 1 >= ? then 'DOWN' else 'DEGRADED' end, last_failure_at = ?, updated_at = ?, version = version + 1 where code = ?",
                parameters.breakerFailureThreshold(),
                now,
                now,
                integrationCode);
        String next = status(integrationCode);
        publishIfChanged(integrationCode, previous, next, now);
    }

    private String status(String code) {
        return jdbcTemplate.query(
                "select status from sys.itg_config where code = ?",
                rs -> rs.next() ? rs.getString(1) : null,
                code);
    }

    private void publishIfChanged(
            String integrationCode, String previous, String next, OffsetDateTime changedAt) {
        if (!next.equals(previous)) {
            eventPublisher.publishEvent(
                    new IntegrationStatusChanged(integrationCode, previous, next, changedAt));
        }
    }
}
