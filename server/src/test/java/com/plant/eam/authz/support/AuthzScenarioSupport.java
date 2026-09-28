package com.plant.eam.authz.support;

import com.plant.eam.support.DemoScenarioSupport;
import com.plant.eam.support.DemoScenarioSupport.DemoUsers;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

public abstract class AuthzScenarioSupport extends DemoScenarioSupport {

    @Autowired protected JdbcTemplate authzJdbc;

    protected UUID authorRoleId(DemoUsers users) {
        String suffix =
                users.authorUsername().substring(users.authorUsername().lastIndexOf('-') + 1);
        return authzJdbc.queryForObject(
                "select id from sys.auth_role where code = ?", UUID.class, "ROLE_A_" + suffix);
    }

    protected UUID personId(UUID userId) {
        return authzJdbc.queryForObject(
                "select person_id from sys.iam_user where id = ?", UUID.class, userId);
    }

    protected UUID organizationId(UUID userId) {
        return authzJdbc.queryForObject(
                "select org_unit_id from sys.org_person where id = (select person_id from sys.iam_user where id = ?)",
                UUID.class,
                userId);
    }
}
