package com.plant.eam.maint.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class WorkOrderScope implements DocScopeApi {
    private final JdbcTemplate db;

    WorkOrderScope(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "WO";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,exec_org_id,specialty_code,domain_code from maint.work_order where id=?",
                        (rs, n) -> {
                            Set<UUID> orgs = new HashSet<>();
                            orgs.add(rs.getObject(1, UUID.class));
                            var current = rs.getObject(2, UUID.class);
                            if (current != null) orgs.add(current);
                            return new DocumentScope(
                                    orgs, rs.getString(3), rs.getString(4), true, true, true);
                        },
                        id)
                .stream()
                .findFirst();
    }
}
