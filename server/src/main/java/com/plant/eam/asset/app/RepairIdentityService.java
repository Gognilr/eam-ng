package com.plant.eam.asset.app;

import com.plant.eam.asset.api.RepairIdentityApi;
import com.plant.eam.authz.api.UserScopeApi;
import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;

@org.springframework.stereotype.Service
@NoDataScope(reason = "仅按工单责任人设备写范围和锁定实物检验原安装，不暴露设备内容")
class RepairIdentityService implements RepairIdentityApi {
    private final JdbcTemplate db;
    private final UserScopeApi scopes;
    private final org.springframework.beans.factory.ObjectProvider<DocScopeApi> providers;

    RepairIdentityService(
            JdbcTemplate db,
            UserScopeApi scopes,
            org.springframework.beans.factory.ObjectProvider<DocScopeApi> providers) {
        this.db = db;
        this.scopes = scopes;
        this.providers = providers;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean matches(
            UUID actor, UUID equipment, UUID installation, String code, String useStatus) {
        var owners = providers.stream().filter(p -> "EQUIPMENT".equals(p.docType())).toList();
        if (owners.size() != 1
                || owners.getFirst()
                        .scopeOf(equipment)
                        .filter(
                                s ->
                                        scopes.scopeOf(actor, "EQUIPMENT", true)
                                                .includesDocument(equipment, s, true))
                        .isEmpty()) return false;
        return db.queryForList(
                                """
            select e.id from asset.equipment e join asset.install_hist h on h.equipment_id=e.id
            where e.id=? and h.id=? and e.equip_code=? and h.removed_at is null and e.location_id=h.location_id
                and e.use_status=? for update of e,h
            """,
                                UUID.class,
                                equipment,
                                installation,
                                code,
                                useStatus)
                        .size()
                == 1;
    }
}
