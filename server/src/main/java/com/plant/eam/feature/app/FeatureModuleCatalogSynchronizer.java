package com.plant.eam.feature.app;

import com.plant.eam.common.Ids;
import com.plant.eam.common.module.EamModule;
import com.plant.eam.common.module.ModuleFeatureDef;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(10)
class FeatureModuleCatalogSynchronizer implements ApplicationRunner {

    private static final String UPSERT_MODULE_SQL =
            """
            insert into sys.mod_module (id, code, name, parent_code, toggleable, enabled, degradation_note, created_at, updated_at, version)
            values (?, ?, ?, ?, ?, true, ?, ?, ?, 0)
            on conflict (code) do update
                set name = excluded.name,
                    parent_code = excluded.parent_code,
                    toggleable = excluded.toggleable,
                    degradation_note = excluded.degradation_note,
                    enabled = case when excluded.toggleable then sys.mod_module.enabled else true end,
                    updated_at = excluded.updated_at,
                    version = sys.mod_module.version + 1
            where (sys.mod_module.name, sys.mod_module.parent_code, sys.mod_module.toggleable, sys.mod_module.degradation_note)
                is distinct from (excluded.name, excluded.parent_code, excluded.toggleable, excluded.degradation_note)
                or (not excluded.toggleable and not sys.mod_module.enabled)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final Ids ids;
    private final Clock clock;
    private final List<EamModule> modules;

    FeatureModuleCatalogSynchronizer(
            JdbcTemplate jdbcTemplate, Ids ids, Clock clock, List<EamModule> modules) {
        this.jdbcTemplate = jdbcTemplate;
        this.ids = ids;
        this.clock = clock;
        this.modules = modules;
    }

    @Override
    public void run(ApplicationArguments args) {
        Set<String> moduleCodes = new HashSet<>();
        for (EamModule module : modules) {
            if (!moduleCodes.add(module.code())) {
                throw new IllegalStateException("模块编码重复：" + module.code());
            }
            upsert(
                    module.code(),
                    module.name(),
                    null,
                    module.toggleable(),
                    module.degradationNote());
        }
        for (EamModule module : modules) {
            for (ModuleFeatureDef feature : module.subFeatures()) {
                if (!moduleCodes.contains(module.code()) || !moduleCodes.add(feature.code())) {
                    throw new IllegalStateException("模块或子功能编码重复：" + feature.code());
                }
                upsert(
                        feature.code(),
                        feature.name(),
                        module.code(),
                        true,
                        feature.degradationNote());
            }
        }
    }

    private void upsert(
            String code,
            String name,
            String parentCode,
            boolean toggleable,
            String degradationNote) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        UUID id = ids.newId();
        jdbcTemplate.update(
                UPSERT_MODULE_SQL,
                id,
                code,
                name,
                parentCode,
                toggleable,
                degradationNote,
                now,
                now);
    }
}
