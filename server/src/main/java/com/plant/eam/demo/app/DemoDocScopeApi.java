package com.plant.eam.demo.app;

import com.plant.eam.common.security.DocScopeApi;
import java.util.Optional;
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
    public Optional<UUID> ownerOrgId(UUID docId) {
        return jdbcTemplate
                .query(
                        "select owner_org_id from demo.demo_request where id = ?",
                        (rs, rowNum) -> rs.getObject(1, UUID.class),
                        docId)
                .stream()
                .findFirst();
    }
}
