package com.plant.eam.org.app;

import com.plant.eam.common.security.DocScopeApi;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OrgDocScopeApi implements DocScopeApi {

    private final JdbcTemplate jdbcTemplate;

    public OrgDocScopeApi(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String docType() {
        return "ORG_PERSON";
    }

    @Override
    public Optional<UUID> ownerOrgId(UUID docId) {
        return jdbcTemplate
                .query(
                        "select org_unit_id from sys.org_person where id = ?",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        docId)
                .stream()
                .findFirst();
    }
}
