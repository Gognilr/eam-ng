package com.plant.eam.asset.app;

import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import com.plant.eam.common.security.NoDataScope;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "common拥有安全SPI仅返回分类域/专业归属，不返回用户业务详情")
class ClassificationScopeProvider implements DocScopeApi {
    private final JdbcTemplate jdbc;

    ClassificationScopeProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String docType() {
        return "ASSET_CLASS";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        if (id == null) return Optional.empty();
        return jdbc
                .query(
                        "select specialty_code,domain_code from asset.equip_class where id=?",
                        (rs, index) ->
                                new DocumentScope(
                                        Set.of(),
                                        rs.getString("specialty_code"),
                                        rs.getString("domain_code"),
                                        false,
                                        true,
                                        true),
                        id)
                .stream()
                .findFirst();
    }
}
