package com.plant.eam.integration.app;

import com.plant.eam.common.Ids;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(20)
class IntegrationCatalogSynchronizer implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final IntegrationCatalog catalog;

    IntegrationCatalogSynchronizer(
            JdbcTemplate jdbcTemplate, Ids ids, Clock clock, IntegrationCatalog catalog) {
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.catalog = catalog;
    }

    @Override
    public void run(ApplicationArguments args) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        for (IntegrationDefinition definition : catalog.all()) {
            jdbcTemplate.update(
                    "insert into sys.itg_config (id, code, name, owner_module, enabled, status, consecutive_failures, created_at, updated_at, version) values (?, ?, ?, ?, false, 'UNKNOWN', 0, ?, ?, 0) on conflict (code) do update set name = excluded.name, owner_module = excluded.owner_module where (sys.itg_config.name, sys.itg_config.owner_module) is distinct from (excluded.name, excluded.owner_module)",
                    ids.newId(),
                    definition.code(),
                    definition.name(),
                    definition.ownerModule(),
                    now,
                    now);
        }
    }
}
