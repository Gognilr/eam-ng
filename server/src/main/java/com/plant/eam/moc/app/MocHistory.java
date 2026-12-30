package com.plant.eam.moc.app;

import static com.plant.eam.moc.app.MocStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.moc.api.MocModel.MocFile;
import com.plant.eam.moc.domain.MocRules;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class MocHistory implements EquipmentBusinessSourceProvider {
    private final JdbcTemplate db;
    private final MocStore store;
    private final ObjectMapper json;

    public MocHistory(JdbcTemplate db, MocStore store, ObjectMapper json) {
        this.db = db;
        this.store = store;
        this.json = json;
    }

    public String docType() {
        return "MOC";
    }

    public Authorization verify(Request request) {
        var f = store.get(request.docId(), true);
        return db
                .query(
                        """
            select action,created_at,created_by from moc.revision where doc_id=? and version=? and id=?
              and action in ('close','restore-done') and snapshot->>'status'='CLOSED'
            """,
                        (r, n) -> {
                            var actor =
                                    store.require(
                                            "close".equals(r.getString(1))
                                                    ? "moc:verify"
                                                    : "moc:manage");
                            UUID eq = request.equipmentId();
                            if (!actor.id().equals(r.getObject(3, UUID.class))
                                    || !devices(f).contains(eq)
                                    || !request.equals(
                                            event(
                                                    f,
                                                    eq,
                                                    request.actionInstanceId(),
                                                    r.getObject(2, OffsetDateTime.class))))
                                throw denied();
                            return new Authorization(
                                    request, actor.id(), actor.username(), f.number, null);
                        },
                        f.id,
                        f.version,
                        request.actionInstanceId())
                .stream()
                .findFirst()
                .orElseThrow(MocStore::denied);
    }

    static Set<UUID> devices(MocFile f) {
        var result = new LinkedHashSet<UUID>();
        if (f.equipment != null) result.add(f.equipment);
        f.affected.stream()
                .filter(a -> "EQUIPMENT".equals(a.kind()))
                .forEach(a -> result.add(a.id()));
        return result;
    }

    static Request event(MocFile f, UUID eq, UUID action, OffsetDateTime at) {
        return MocRules.event(f.id, eq, action, f.title, at.toInstant().toString());
    }
}
