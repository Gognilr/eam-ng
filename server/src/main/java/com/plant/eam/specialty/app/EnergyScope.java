package com.plant.eam.specialty.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "仅向平台提供原件的三维归属")
final class EnergyScope implements DocScopeApi {
    private final JdbcTemplate db;

    EnergyScope(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "ENERGY";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code,domain_code from specialty.energy where id=?",
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        r.getString(3),
                                        true,
                                        true,
                                        true),
                        id)
                .stream()
                .findFirst();
    }
}
