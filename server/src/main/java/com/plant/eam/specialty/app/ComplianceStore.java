package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ComplianceRules.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.Compliance.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "原件按组织、专业、域及实物复核，后台限已绑定来源")
public class ComplianceStore implements com.plant.eam.file.spi.BusinessFileOwnerProvider {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final CurrentUserApi current;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final AuditApi audit;
    private final Clock clock;
    private final FeatureFlagApi flags;
    private final ObjectProvider<MobileIdentityApi> mobile;

    public ComplianceStore(
            JdbcTemplate db,
            ObjectMapper json,
            CurrentUserApi current,
            UserQueryApi users,
            OrgQueryApi org,
            PermissionApi rights,
            UserScopeApi scopes,
            DataScopeChecker access,
            AuditApi audit,
            Clock clock,
            FeatureFlagApi flags,
            ObjectProvider<MobileIdentityApi> mobile) {
        this.db = db;
        this.json = json;
        this.current = current;
        this.users = users;
        this.org = org;
        this.rights = rights;
        this.scopes = scopes;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
        this.flags = flags;
        this.mobile = mobile;
    }

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static BizException missing() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static void require(boolean ok) {
        if (!ok) throw new BizException(CommonErrors.BAD_REQUEST);
    }

    static void expect(boolean ok) {
        if (!ok) throw conflict();
    }

    static boolean text(String v) {
        return v != null && !v.isBlank();
    }

    static boolean meter(Definition d) {
        return "METER_VERIFY".equals(d.kind());
    }

    static boolean annual(Definition d) {
        return "SE_SELF_CHECK".equals(d.kind());
    }

    static boolean periodic(Definition d) {
        return "SE_INSPECTION".equals(d.kind()) && "PERIODIC".equals(d.subType());
    }

    public String docType() {
        return "COMPLIANCE";
    }

    public OffsetDateTime now() {
        return OffsetDateTime.now(clock.withZone(ZONE));
    }

    public LocalDate today() {
        return now().toLocalDate();
    }

    public CurrentUser actor() {
        var u = current.current();
        var ref = users.user(u.id()).filter(UserRef::active).orElseThrow(ComplianceStore::denied);
        if (u.mustChangePassword()
                || u.personId() == null
                || u.orgUnitId() == null
                || !u.personId().equals(ref.personId())
                || !u.orgUnitId().equals(ref.orgUnitId())
                || !"ACTIVE".equals(org.person(u.personId()).status())
                || !org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId())
                || ref.restrictedOrgId() != null && !ref.restrictedOrgId().equals(u.orgUnitId())
                || u.deviceId() != null && !mobile.getObject().currentUserWithinTerminalScope())
            throw denied();
        return u;
    }

    public CurrentUser web(String right) {
        var u = actor();
        if (u.deviceId() != null || !has(u.id(), right)) throw denied();
        return u;
    }

    public boolean has(UUID actor, String right) {
        return rights.has(actor, "specialty:" + right);
    }

    public boolean allows(
            UUID actor, UUID id, UUID owner, String specialty, String domain, boolean write) {
        return owner != null
                && specialty != null
                && domain != null
                && scopes.scopeOf(actor, "COMPLIANCE", write)
                        .includesDocument(
                                id,
                                new DocumentScope(
                                        Set.of(owner), specialty, domain, true, true, true),
                                write);
    }

    public void writable(UUID actor, EquipmentRef e) {
        access.requireWrite("EQUIPMENT", e.id());
        if (!allows(actor, null, e.ownerOrgId(), e.specialtyCode(), e.domainCode(), true))
            throw missing();
    }

    public UUID replay(UUID op, String action, Object input) {
        var u = actor();
        db.query(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                rs -> {},
                "compliance/" + op);
        return db
                .query(
                        """
            select subject,actor=? and device_id is not distinct from cast(? as uuid) and action=? and request=cast(? as jsonb)
            from specialty.receipt where op_id=?
            """,
                        (r, n) -> {
                            expect(r.getBoolean(2));
                            return r.getObject(1, UUID.class);
                        },
                        u.id(),
                        u.deviceId(),
                        action,
                        json.writeValueAsString(input),
                        op)
                .stream()
                .findFirst()
                .orElse(null);
    }

    public void save(UUID op, UUID id, String action, Object input) {
        var u = actor();
        db.update(
                "insert into specialty.receipt values(?,?,?,?,?,cast(? as jsonb),?)",
                op,
                u.id(),
                u.deviceId(),
                id,
                action,
                json.writeValueAsString(input),
                now());
        audit(id, action, u.id());
    }

    public void audit(UUID id, String action, UUID actor) {
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "specialty." + action,
                                "specialty",
                                docType(),
                                id,
                                actor,
                                null,
                                "合规业务办理",
                                Map.of("action", action)))
                == null) throw denied();
    }

    public List<String> actions(Definition d, String status, String send, UUID order, UUID actor) {
        var a = new ArrayList<String>();
        if (meter(d) && !has(actor, "meter:edit") || !has(actor, "compliance:execute")) return a;
        if (meter(d) && "PRE_USE".equals(d.meter().method()) && "IN_PROGRESS".equals(status))
            return a;
        if ("RETURNED".equals(send)) a.add("close");
        if ("PLANNED".equals(status)) {
            if (annual(d)) {
                if (has(actor, "se:manage")) a.add("issue");
            } else if (meter(d)) a.add("PRE_USE".equals(d.meter().method()) ? "pre-use" : "send");
            else a.add("start");
        }
        if ("IN_PROGRESS".equals(status)) a.add("SENT".equals(send) ? "return" : "complete");
        if ("RECTIFY".equals(status)) {
            if (order == null && rights.has(actor, "maint:wo:create")) a.add("order");
            a.add("recheck");
        }
        return a;
    }

    static final String BASE =
            """
        select t.*,i.equipment_id,i.equipment_code,i.equipment_name,i.class_id,i.registration_id,
        i.register_code,i.definition,i.enabled from specialty.compliance_task t
        join specialty.compliance_item i on i.id=t.item_id

            where (cast(? as uuid) is null or t.id=?) and (cast(? as integer) is null or extract(year from t.due_date)=?)
            and exists(select 1 from jsonb_to_recordset(cast(? as jsonb))
              as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
              where (g.all_organizations or jsonb_exists(g.org_ids,cast(t.owner_org_id as text)))
              and (g.all_specialties or jsonb_exists(g.specialty_codes,t.specialty_code))
              and (g.all_domains or jsonb_exists(g.domain_codes,t.domain_code)))
            order by t.due_date,t.id
            """;

    public List<ComplianceTask> list(UUID id, Integer year, boolean lock) {
        var who = actor().id();
        if (!has(who, "compliance:view") || !rights.has(who, "asset:equipment:view"))
            throw denied();
        var filter = scopes.scopeOf(who, docType(), false);
        var ban = flags.enabled("specialty.se-overdue-ban");
        var day = today();
        if (lock) {
            if (id == null || !access.canRead(docType(), id)) throw missing();
            access.requireWrite(docType(), id);
            db.queryForList(
                    """
                select t.id from specialty.compliance_task t join specialty.compliance_item i on i.id=t.item_id
                where t.id=? for update of t,i
                """,
                    UUID.class,
                    id);
        }
        var tasks =
                db.query(
                        BASE,
                        (r, n) -> {
                            UUID key = r.getObject("id", UUID.class),
                                    equipment = r.getObject("equipment_id", UUID.class);
                            UUID owner = r.getObject("owner_org_id", UUID.class),
                                    order = r.getObject("work_order_id", UUID.class);
                            String spec = r.getString("specialty_code"),
                                    domain = r.getString("domain_code");
                            var d = json.readValue(r.getString("definition"), Definition.class);
                            if (!access.canRead("EQUIPMENT", equipment)
                                    || meter(d) && !has(who, "meter:view")) return null;
                            boolean write =
                                    allows(who, key, owner, spec, domain, true)
                                            && r.getBoolean("enabled");
                            var due = r.getObject("due_date", LocalDate.class);
                            String status = r.getString("status"),
                                    send = r.getString("send_status");
                            boolean open =
                                    r.getBoolean("enabled")
                                            && !Set.of("DONE", "CANCELLED").contains(status);
                            return new ComplianceTask(
                                    key,
                                    r.getInt("version"),
                                    r.getObject("item_id", UUID.class),
                                    equipment,
                                    r.getString("equipment_code"),
                                    r.getString("equipment_name"),
                                    r.getObject("class_id", UUID.class),
                                    owner,
                                    spec,
                                    domain,
                                    r.getObject("registration_id", UUID.class),
                                    r.getString("register_code"),
                                    d,
                                    due,
                                    status,
                                    send,
                                    r.getString("agency"),
                                    r.getObject("backlog_id", UUID.class),
                                    r.getObject("check_id", UUID.class),
                                    order,
                                    r.getObject("completed_on", LocalDate.class),
                                    r.getObject("on_time", Boolean.class),
                                    open && day.isAfter(due),
                                    open && block(ban, d.banApplicable(), due, day),
                                    write ? actions(d, status, send, order, who) : List.of());
                        },
                        id,
                        id,
                        year,
                        year,
                        filter.scopeGrantsJson());
        return tasks.stream().filter(Objects::nonNull).toList();
    }

    public ComplianceTask task(UUID id, boolean write) {
        var task =
                list(Objects.requireNonNull(id), null, write).stream()
                        .findFirst()
                        .orElseThrow(ComplianceStore::missing);
        if (write) access.requireWrite(docType(), id);
        return task;
    }

    public TaskHistory detail(UUID id) {
        var t = task(id, false);
        var history =
                db.query(
                        "select * from specialty.result_version where task_id=? order by revision desc",
                        (r, n) ->
                                new Certificate(
                                        r.getObject("id", UUID.class),
                                        r.getInt("revision"),
                                        r.getString("action"),
                                        r.getObject("created_by", UUID.class),
                                        r.getObject("created_at", OffsetDateTime.class),
                                        json.readValue(
                                                r.getString("payload"), ComplianceCommand.class)),
                        id);
        return new TaskHistory(t, history);
    }

    public boolean canRead(UUID actorId, UUID id) {
        if (id == null) return false;
        return actorId.equals(actor().id()) && !list(id, null, false).isEmpty();
    }

    public UUID requireWrite(UUID actorId, UUID id) {
        var t = task(id, true);
        if (!actorId.equals(actor().id())
                || !has(actorId, "compliance:execute")
                || meter(t.definition()) && !has(actorId, "meter:edit")
                || !"IN_PROGRESS".equals(t.status())) throw denied();
        return actorId;
    }
}
