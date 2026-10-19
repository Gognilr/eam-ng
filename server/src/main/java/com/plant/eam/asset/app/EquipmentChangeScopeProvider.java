package com.plant.eam.asset.app;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "Q-565：common安全SPI只读申请原属地/专业/域快照，不返回业务详情或替换为设备当前归属")
class EquipmentChangeScopeProvider implements DocScopeApi {
    private final JdbcTemplate jdbc;

    EquipmentChangeScopeProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String docType() {
        return "EQUIP_CHANGE";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        if (id == null) return Optional.empty();
        return jdbc
                .query(
                        "select owner_org_id,specialty_code,domain_code from asset.equipment_change where id=?",
                        (rs, n) ->
                                new DocumentScope(
                                        Set.of(rs.getObject("owner_org_id", UUID.class)),
                                        rs.getString("specialty_code"),
                                        rs.getString("domain_code"),
                                        true,
                                        true,
                                        true),
                        id)
                .stream()
                .findFirst();
    }
}
