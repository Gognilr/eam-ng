package com.plant.eam.org.app;

import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class OrgPersonQualificationDocScopeApi implements DocScopeApi {

    private final JdbcTemplate jdbcTemplate;

    public OrgPersonQualificationDocScopeApi(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String docType() {
        return "ORG_PERSON_QUAL";
    }

    @Override
    public Optional<DocumentScope> scopeOf(UUID docId) {
        return jdbcTemplate
                .query(
                        "select person.org_unit_id from sys.org_person_qualification qualification join sys.org_person person on person.id = qualification.person_id where qualification.id = ?",
                        (rs, rowNum) ->
                                new DocumentScope(
                                        Set.of(rs.getObject(1, UUID.class)),
                                        null,
                                        null,
                                        true,
                                        false,
                                        false),
                        docId)
                .stream()
                .findFirst();
    }
}
