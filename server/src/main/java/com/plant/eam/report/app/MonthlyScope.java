package com.plant.eam.report.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

@org.springframework.stereotype.Component
@NoDataScope(reason = "仅提供月报三维范围，读取仍逐项核对原件")
class MonthlyScope implements DocScopeApi {
    private final JdbcTemplate db;

    MonthlyScope(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "MONTHLY_REPORT";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code,domain_code from report.monthly_report where id=?",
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
