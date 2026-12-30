package com.plant.eam.contractor.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "仅提供属地和专业给对象级数据范围判定")
final class CompanyScopeProvider implements DocScopeApi {
    private final JdbcTemplate db;

    CompanyScopeProvider(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "CONTRACTOR_COMPANY";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code from contractor.company where id=?",
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        null,
                                        true,
                                        true,
                                        false),
                        id)
                .stream()
                .findFirst();
    }
}
