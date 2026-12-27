package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.common.*;
import com.plant.eam.common.imports.ImportFingerprint;
import com.plant.eam.common.security.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;

import tools.jackson.databind.ObjectMapper;

import java.time.*;
import java.util.*;

/** 04 §7。按用户和操作绑定原件，移动 opId 全局判重。只返回标识供原范围服务重读。 */
@Component
@NoDataScope(reason = "仅按当前主体、终端和提交键核对摘要，不存请求原文；结果需经业务范围重读")
class InspectionReceipts {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    InspectionReceipts(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Receipt(UUID id, int version, OffsetDateTime at) {}

    record Request(UUID key, UserPrincipal actor, String action, String hash, Receipt replay) {}

    String hash(Object... values) {
        return ImportFingerprint.of(json.writeValueAsString(values));
    }

    Request request(UUID key, UserPrincipal user, String action, Object... values) {
        if (key == null) return new Request(null, user, action, null, null);
        String digest = hash(values);
        db.queryForList("select pg_advisory_xact_lock(hashtextextended(cast(? as text),0))", key);
        var rows =
                db.query(
                        """
                        select * from inspection.write_receipt where request_key=?
                          and ((? and device_id is not null) or (not ? and device_id is null and actor_id=?))
                        """,
                        (r, n) -> {
                            if (!user.userId().equals(r.getObject("actor_id", UUID.class))
                                    || !Objects.equals(
                                            user.deviceId(), r.getObject("device_id", UUID.class))
                                    || !action.equals(r.getString("action"))
                                    || !digest.equals(r.getString("binding"))) throw changed();
                            return new Receipt(
                                    r.getObject("result_id", UUID.class),
                                    r.getInt("result_version"),
                                    r.getObject("created_at", OffsetDateTime.class));
                        },
                        key,
                        user.deviceId() != null,
                        user.deviceId() != null,
                        user.userId());
        return new Request(key, user, action, digest, rows.isEmpty() ? null : rows.getFirst());
    }

    void finish(Request r, UUID id, int version, OffsetDateTime now) {
        if (r.key() == null) return;
        written(
                db.update(
                        """
                        insert into inspection.write_receipt(actor_id,device_id,request_key,action,binding,result_id,result_version,created_at)
                        values(?,?,?,?,?,?,?,?)
                        """,
                        r.actor().userId(),
                        r.actor().deviceId(),
                        r.key(),
                        r.action(),
                        r.hash(),
                        id,
                        version,
                        now));
    }
}
