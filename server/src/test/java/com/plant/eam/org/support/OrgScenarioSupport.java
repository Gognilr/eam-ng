package com.plant.eam.org.support;

import com.plant.eam.support.PostgresTestSupport;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

public abstract class OrgScenarioSupport extends PostgresTestSupport {

    @Autowired protected JdbcTemplate jdbcTemplate;

    protected String code() {
        return "AC" + UUID.randomUUID().toString().replace("-", "").toUpperCase().substring(0, 30);
    }

    protected UUID addOrgType(String typeCode, String name) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "insert into sys.org_type (id, code, name) values (?, ?, ?)", id, typeCode, name);
        return id;
    }
}
