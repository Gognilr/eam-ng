package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class GateAccess {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final CurrentUserApi current;
    private final UserScopeApi scopes;
    private final OrgQueryApi org;
    private final ObjectMapper json;
    private final NotifyApi notify;
    private final AuditApi audit;

    public GateAccess(
            JdbcTemplate db,
            ContractorAccess access,
            CurrentUserApi current,
            UserScopeApi scopes,
            OrgQueryApi org,
            ObjectMapper json,
            NotifyApi notify,
            AuditApi audit) {
        this.db = db;
        this.access = access;
        this.current = current;
        this.scopes = scopes;
        this.org = org;
        this.json = json;
        this.notify = notify;
        this.audit = audit;
    }

    static final String ENTRY = "ENTRY_PERMIT", MATERIAL = "MATERIAL_PASS";

    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<PermissionApi> permissions;

    void notifyDuty(String permission, String topic, UUID id, String text) {
        for (var user :
                permissions.getObject().usersWithPermission("contractor:" + permission, null)) {
            if (user.active() && scopes.canReadForDelivery(user.id(), ENTRY, id))
                alert(topic, ENTRY, id, user.id(), text);
        }
    }

    UUID operator(boolean mobile) {
        var actor = access.require("gate:operate");
        if (mobile) {
            var kind = current.current().deviceKind();
            if (!"EX_PAD".equals(kind) && !"EX_PHONE".equals(kind)) throw absent();
            return access.device();
        }
        if (current.current().deviceId() != null) throw absent();
        return null;
    }

    boolean host(UUID owner) {
        return org.currentPostOrgUnitIds(current.current().personId()).contains(owner)
                && "ACTIVE".equals(org.unit(owner).status());
    }

    boolean allows(String type, UUID id, UUID owner, String specialty, boolean write) {
        var scope = scopes.scopeOf(access.actor(), type, write);
        return scope.includesDocument(
                id, new DocumentScope(Set.of(owner), specialty, null, true, true, false), write);
    }

    boolean visible(String type, Map<String, Object> row, boolean write) {
        return allows(
                type,
                (UUID) row.get("id"),
                (UUID) row.get("owner_org_id"),
                (String) row.get("specialty_code"),
                write);
    }

    Map<String, Object> row(String type, UUID id, boolean lock) {
        var rows =
                ENTRY.equals(type)
                        ? db.queryForList(
                                lock
                                        ? "select * from contractor.entry_permit where id=? for update"
                                        : "select * from contractor.entry_permit where id=?",
                                id)
                        : db.queryForList(
                                lock
                                        ? "select * from contractor.material_pass where id=? for update"
                                        : "select * from contractor.material_pass where id=?",
                                id);
        if (rows.isEmpty()) throw absent();
        return rows.getFirst();
    }

    Map<String, Object> read(String type, UUID id, boolean lock, boolean write) {
        var data = row(type, id, lock);
        if (!visible(type, data, false) || write && !visible(type, data, true)) throw absent();
        return data;
    }

    void hostWrite(String type, Map<String, Object> row) {
        if (!host((UUID) row.get("owner_org_id")) || !visible(type, row, true)) throw absent();
    }

    static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            value.getBytes(
                                                    java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    GateReceipt start(UUID operation, String action, Object body) {
        var hash = digest(action + "|" + json.writeValueAsString(body));
        var device = current.current().deviceId();
        var actor = access.actor();
        if (db.update(
                        """
            insert into contractor.gate_operation(operation_id,device_id,created_by,fingerprint) values(?,?,?,?)
            on conflict(operation_id) do nothing
            """,
                        operation,
                        device,
                        actor,
                        hash)
                == 1) return null;
        var row =
                db.queryForMap(
                        "select * from contractor.gate_operation where operation_id=? for update",
                        operation);
        if (!actor.equals(row.get("created_by")) || !Objects.equals(device, row.get("device_id")))
            throw absent();
        if (!hash.equals(row.get("fingerprint")) || row.get("outcome") == null) throw conflict();
        return new GateReceipt((UUID) row.get("target_id"), (String) row.get("outcome"));
    }

    GateReceipt finish(UUID op, UUID id, String result, String action) {
        if (db.update(
                        """
            update contractor.gate_operation set target_id=?,outcome=?,updated_at=?,version=version+1
            where operation_id=? and created_by=? and outcome is null
            """,
                        id,
                        result,
                        access.now(),
                        op,
                        access.actor())
                != 1) throw conflict();
        access.log(action, id);
        return new GateReceipt(id, result);
    }

    List<GateReview> reviews(UUID id) {
        return db.query(
                "select stage,instance_id,result,completion_id from contractor.entry_review where doc_id=? order by id",
                (r, n) ->
                        new GateReview(
                                r.getString(1),
                                r.getObject(2, UUID.class),
                                r.getString(3),
                                r.getObject(4, UUID.class)),
                id);
    }

    void alert(String topic, String type, UUID id, UUID recipient, String text) {
        if (recipient != null
                && db.update(
                                """
            insert into contractor.gate_alert(topic,target_id,recipient_id) values(?,?,?) on conflict do nothing
            """,
                                topic,
                                id,
                                recipient)
                        == 1)
            notify.publish(
                    new NotifyCommand(
                            recipient,
                            "contractor." + topic,
                            "WARNING",
                            text,
                            "请在原单核对当前状态与待办。",
                            type,
                            id));
    }

    void audit(String action, String type, UUID id) {
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "contractor." + action,
                        "contractor",
                        type,
                        id,
                        null,
                        null,
                        "入厂和放行状态变化",
                        Map.of()));
    }

    static LocalDate date(Map<String, Object> row, String field) {
        var value = row.get(field);
        return value == null ? null : ((java.sql.Date) value).toLocalDate();
    }

    static UUID token(String code, String prefix) {
        if (code == null || !code.startsWith(prefix)) throw absent();
        try {
            return UUID.fromString(code.substring(prefix.length()));
        } catch (IllegalArgumentException ex) {
            throw absent();
        }
    }
}
