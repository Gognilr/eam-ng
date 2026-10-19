package com.plant.eam.org.app;

import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Q-495：仅新增组织引用的目标范围；不改变原组织树目录接口。 */
@Component
public class OrgUnitDocScopeApi implements DocScopeApi {
    private final JdbcTemplate jdbc;

    public OrgUnitDocScopeApi(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String docType() {
        return "ORG_UNIT";
    }

    @Override
    public Optional<DocumentScope> scopeOf(UUID id) {
        return jdbc
                .query(
                        "select id from sys.org_unit where id=?",
                        (rs, n) ->
                                new DocumentScope(
                                        Set.of(rs.getObject(1, UUID.class)),
                                        null,
                                        null,
                                        true,
                                        false,
                                        false),
                        id)
                .stream()
                .findFirst();
    }
}
