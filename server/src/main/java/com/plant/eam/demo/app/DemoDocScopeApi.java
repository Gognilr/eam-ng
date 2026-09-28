package com.plant.eam.demo.app;

import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "test"})
public class DemoDocScopeApi implements DocScopeApi {

    private final JdbcTemplate jdbcTemplate;

    public DemoDocScopeApi(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String docType() {
        return "DEMO_REQ";
    }

    @Override
    public Optional<DocumentScope> scopeOf(UUID docId) {
        return jdbcTemplate
                .query(
                        "select owner_org_id from demo.demo_request where id = ?",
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
