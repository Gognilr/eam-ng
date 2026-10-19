package com.plant.eam.asset.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "Q-500：common安全SPI只读取设备自有组织/专业/资产域归属，不返回用户业务详情")
class EquipmentScopeProvider implements DocScopeApi {
    private final JdbcTemplate jdbc;

    EquipmentScopeProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String docType() {
        return "EQUIPMENT";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        if (id == null) return Optional.empty();
        return jdbc
                .query(
                        "select owner_org_id,specialty_code,domain_code from asset.equipment where id=?",
                        (rs, n) -> {
                            UUID owner = rs.getObject("owner_org_id", UUID.class);
                            return new DocumentScope(
                                    owner == null ? Set.of() : Set.of(owner),
                                    rs.getString("specialty_code"),
                                    rs.getString("domain_code"),
                                    true,
                                    true,
                                    true);
                        },
                        id)
                .stream()
                .findFirst();
    }
}
