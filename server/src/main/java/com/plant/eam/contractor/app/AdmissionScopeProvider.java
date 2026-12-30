package com.plant.eam.contractor.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "准入单只按原单位提供属地和专业，不提供人员资料")
final class AdmissionScopeProvider implements DocScopeApi {
    private final JdbcTemplate db;

    AdmissionScopeProvider(JdbcTemplate db) {
        this.db = db;
    }

    public String docType() {
        return "CONTRACTOR_ADMISSION";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        """
                select c.owner_org_id,c.specialty_code from contractor.company_admission a
                join contractor.company c on c.id=a.company_id where a.id=?
                """,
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
