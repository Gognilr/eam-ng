package com.plant.eam.pm.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
class PmScopes {
    private record Provider(String kind, JdbcTemplate db) implements DocScopeApi {
        public String docType() {
            return PmStore.doc(kind);
        }

        public Optional<DocumentScope> scopeOf(UUID id) {
            return db
                    .query(
                            "select owner_org_id,specialty_code,domain_code from pm.entry where kind=? and id=?",
                            (q, n) ->
                                    new DocumentScope(
                                            Set.of(q.getObject(1, UUID.class)),
                                            q.getString(2),
                                            q.getString(3),
                                            true,
                                            q.getString(2) != null,
                                            q.getString(3) != null),
                            kind,
                            id)
                    .stream()
                    .findFirst();
        }
    }

    @Bean
    DocScopeApi pmBacklogScope(JdbcTemplate db) {
        return new Provider("BACKLOG", db);
    }

    @Bean
    DocScopeApi pmPlanScope(JdbcTemplate db) {
        return new Provider("PLAN", db);
    }

    @Bean
    DocScopeApi pmPlanChangeScope(JdbcTemplate db) {
        return new Provider("PLAN_CHANGE", db);
    }

    @Bean
    DocScopeApi pmProcScope(JdbcTemplate db) {
        return new Provider("PROC", db);
    }

    @Bean
    DocScopeApi pmPmDeferralScope(JdbcTemplate db) {
        return new Provider("PM_DEFERRAL", db);
    }

    @Bean
    DocScopeApi pmApplicationScope(JdbcTemplate db) {
        return new Provider("APPLICATION", db);
    }

    @Bean
    DocScopeApi pmItemScope(JdbcTemplate db) {
        return new Provider("ITEM", db);
    }

    @Bean
    DocScopeApi pmStandardScope(JdbcTemplate db) {
        return new Provider("STANDARD", db);
    }

    @Bean
    DocScopeApi pmDueScope(JdbcTemplate db) {
        return new Provider("DUE", db);
    }

    @Bean
    DocScopeApi pmPointScope(JdbcTemplate db) {
        return new Provider("POINT", db);
    }

    @Bean
    DocScopeApi pmOilScope(JdbcTemplate db) {
        return new Provider("OIL", db);
    }

    @Bean
    DocScopeApi pmRecordScope(JdbcTemplate db) {
        return new Provider("RECORD", db);
    }

    @Bean
    DocScopeApi pmCapacityScope(JdbcTemplate db) {
        return new Provider("CAPACITY", db);
    }

    @Bean
    DocScopeApi forecastScope(JdbcTemplate db) {
        return new DocScopeApi() {
            public String docType() {
                return "PM_FORECAST";
            }

            public Optional<DocumentScope> scopeOf(UUID id) {
                return db
                        .query(
                                "select owner_org_id,specialty_code,domain_code from pm.condition_forecast where id=?",
                                (q, n) ->
                                        new DocumentScope(
                                                Set.of(q.getObject(1, UUID.class)),
                                                q.getString(2),
                                                q.getString(3),
                                                true,
                                                true,
                                                q.getString(3) != null),
                                id)
                        .stream()
                        .findFirst();
            }
        };
    }
}
