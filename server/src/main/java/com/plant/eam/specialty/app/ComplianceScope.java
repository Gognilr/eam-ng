package com.plant.eam.specialty.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

@org.springframework.stereotype.Component
@NoDataScope(reason = "仅向鉴权服务提供原件的三维范围，不返回业务明细")
class ComplianceScope implements DocScopeApi {
    private final JdbcTemplate db;

    ComplianceScope(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "COMPLIANCE";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code,domain_code from specialty.compliance_task where id=?",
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
