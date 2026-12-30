package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.api.PreventionModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;
import static com.plant.eam.hazard.domain.GovernanceRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.imports.ImportFingerprint;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.feature.api.FeatureGuardApi;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.*;

@Component
@NoDataScope(reason = "办理依据当前主体和原件范围，操作号与主体、动作、目标和内容共同绑定")
class PreventionStore {
    static final String ACT = "hazard.act",
            RISK = "hazard.risk",
            RATE = "hazard:act:rate",
            RANK = "hazard:act:view",
            CONFIRM = "hazard:major:confirm",
            EVALUATE = "hazard:major:evaluate",
            EXT = "hazard:ext:edit",
            CONFIG = "hazard:config:edit",
            EDIT = "hazard:risk:edit",
            RISK_VIEW = "hazard:risk:view";
    final HazardAccess access;
    final JdbcTemplate db;
    final ObjectMapper json;
    final DictionaryApi catalog;
    final UserQueryApi users;
    final OrgQueryApi org;
    final Clock clock;
    final Ids ids;
    final ModuleStatusApi status;
    final FeatureGuardApi switches;
    final AuditApi audit;
    final NotifyApi notify;

    PreventionStore(
            HazardAccess access,
            ObjectMapper json,
            DictionaryApi catalog,
            UserQueryApi users,
            OrgQueryApi org,
            Clock clock,
            Ids ids,
            ModuleStatusApi status,
            FeatureGuardApi switches,
            AuditApi audit,
            @Lazy NotifyApi notify) {
        this.access = access;
        db = access.db;
        this.json = json;
        this.catalog = catalog;
        this.users = users;
        this.org = org;
        this.clock = clock;
        this.ids = ids;
        this.status = status;
        this.switches = switches;
        this.audit = audit;
        this.notify = notify;
    }

    OffsetDateTime now() {
        return OffsetDateTime.now(clock.withZone(ZoneId.of("Asia/Shanghai")))
                .truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    UserPrincipal actor(boolean mobile, String permission) {
        var p = access.actor(mobile);
        if (!access.has(p, permission)
                || !users.activeAccountIds(Set.of(p.userId())).contains(p.userId())) throw denied();
        return p;
    }

    void guard(UserPrincipal p, String permission, Runnable validate) {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly || p != actor(p.deviceId() != null, permission))
                            throw denied();
                        validate.run();
                    }
                });
    }

    void requirePerson(UserPrincipal p, UUID person, UUID unit) {
        if (person == null
                || !access.has(p, "sys:person:view")
                || !access.read("ORG_PERSON", person)) throw missing();
        var current = org.person(person);
        if (!"ACTIVE".equals(current.status())
                || unit != null
                        && (!access.has(p, "sys:org:view")
                                || !access.read("ORG_UNIT", unit)
                                || !unit.equals(current.orgUnitId())
                                || !"ACTIVE".equals(org.unit(unit).status()))) throw missing();
    }

    String encode(Object value) {
        return json.writeValueAsString(value);
    }

    String hash(String action, Object body) {
        return ImportFingerprint.of(action, encode(body));
    }

    void log(UUID actor, UUID subject, String action, Object evidence) {
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "hazard." + action,
                                "hazard",
                                null,
                                subject,
                                actor,
                                null,
                                "隐患与风险办理",
                                evidence))
                == null) throw changed();
    }

    UUID once(
            UUID key,
            UserPrincipal p,
            String action,
            Object input,
            java.util.function.Supplier<UUID> save) {
        db.queryForList("select pg_advisory_xact_lock(hashtextextended(cast(? as text),0))", key);
        var hash = hash(action, input);
        var prior =
                db.query(
                        "select created_by,binding,subject from hazard.operation where op=?",
                        (r, n) -> {
                            if (!p.userId().equals(r.getObject(1, UUID.class))
                                    || !hash.equals(r.getString(2))) throw changed();
                            return r.getObject(3, UUID.class);
                        },
                        key);
        if (!prior.isEmpty()) return prior.getFirst();
        var id = save.get();
        db.update(
                "insert into hazard.operation(created_at,created_by,op,binding,subject) values(?,?,?,?,?)",
                now(),
                p.userId(),
                key,
                hash,
                id);
        log(p.userId(), id, action, Map.of("operation", key));
        return id;
    }
}
