package com.plant.eam.asset.app;

import com.plant.eam.common.security.DocScopeApi;
import com.plant.eam.common.security.DocumentScope;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** authz拥有的对象范围查询端口；内部只返回归属，不是用户详情查询旁路。 */
@Component
@com.plant.eam.common.security.NoDataScope(reason = "common安全SPI仅提供DocumentScope归属信息，不返回用户业务详情")
class LocationScopeProvider implements DocScopeApi {
    private final JdbcTemplate jdbc;

    LocationScopeProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String docType() {
        return "ASSET_LOCATION";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        if (id == null) return Optional.empty();
        return jdbc
                .query(
                        "select effective_owner_org_id from asset.location where id=?",
                        (rs, index) -> {
                            UUID owner = rs.getObject("effective_owner_org_id", UUID.class);
                            return new DocumentScope(
                                    owner == null ? Set.of() : Set.of(owner),
                                    null,
                                    null,
                                    true,
                                    false,
                                    false);
                        },
                        id)
                .stream()
                .findFirst();
    }
}
