package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.app.AnomalyStore.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.security.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@NoDataScope(reason = "只向范围 SPI 提供原属地、专业、资产域。异常入口另核原实物、当前实物、位置和原任务")
class AnomalyAccess implements DocScopeApi {
    private final JdbcTemplate db;
    private final ObjectProvider<InspectionAccess> provider;
    private final ObjectProvider<InspectionTasks> tasks;

    AnomalyAccess(
            JdbcTemplate db,
            ObjectProvider<InspectionAccess> provider,
            ObjectProvider<InspectionTasks> tasks) {
        this.db = db;
        this.provider = provider;
        this.tasks = tasks;
    }

    public String docType() {
        return DOC;
    }

    public Optional<DocumentScope> scopeOf(UUID key) {
        return db
                .query(
                        """
                select owner_org_id,specialty_code,domain_code,equipment_id is not null as machine
                from inspection.anomaly where id=?
                """,
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        r.getString(3),
                                        true,
                                        r.getBoolean(4),
                                        r.getBoolean(4)),
                        key)
                .stream()
                .findFirst();
    }

    private static boolean reference(InspectionAccess access, String type, UUID key) {
        return key == null || access.checker.canRead(type, key);
    }

    boolean target(UUID key, Target target, boolean write) {
        var access = provider.getObject();
        return access.scope(DOC, write).includesDocument(key, target.scope(), write)
                && (target.equipment() == null
                        || access.scope(EQUIP, false).includesDocument(null, target.scope(), false))
                && reference(access, EQUIP, target.equipment())
                && reference(access, "ASSET_LOCATION", target.location())
                && reference(access, "ASSET_LOCATION", target.unit());
    }

    boolean allowed(State s, boolean write) {
        var access = provider.getObject();
        if (!target(s.id(), s.target(), write) || !access.checker.canRead(DOC, s.id()))
            return false;
        var origins =
                db.queryForList(
                        """
                select distinct task_id from inspection.anomaly_occurrence where anomaly_id=? and task_id is not null
                """,
                        UUID.class,
                        s.id());
        return origins.stream().allMatch(tasks.getObject()::visible);
    }

    void require(State s, boolean write) {
        if (!allowed(s, write)) throw missing();
        if (write) provider.getObject().checker.requireWrite(DOC, s.id());
    }
}
