package com.plant.eam.org.app;

import com.plant.eam.common.security.DocScopeApi;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OrgPersonPostDocScopeApi implements DocScopeApi {

    private final JdbcTemplate jdbcTemplate;

    public OrgPersonPostDocScopeApi(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String docType() {
        return "ORG_PERSON_POST";
    }

    @Override
    public Optional<UUID> ownerOrgId(UUID docId) {
        return jdbcTemplate
                .query(
                        "select person.org_unit_id from sys.org_person_post assignment join sys.org_person person on person.id = assignment.person_id where assignment.id = ?",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        docId)
                .stream()
                .findFirst();
    }
}
