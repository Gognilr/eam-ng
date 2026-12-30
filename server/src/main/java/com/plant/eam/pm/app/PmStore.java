package com.plant.eam.pm.app;

import static com.plant.eam.pm.app.PmStore.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.PmModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class PmStore {
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<ForecastDesk> forecasts;

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final CurrentUserApi current;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final UserScopeApi scope;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final Clock clock;
    private final AuditApi audit;
    private final NotifyApi notify;
    private final ObjectProvider<MobileIdentityApi> mobile;
    private final ParamApi params;

    public PmStore(
            JdbcTemplate db,
            ObjectMapper json,
            CurrentUserApi current,
            UserQueryApi users,
            OrgQueryApi org,
            UserScopeApi scope,
            PermissionApi rights,
            DataScopeChecker access,
            Clock clock,
            AuditApi audit,
            NotifyApi notify,
            ObjectProvider<MobileIdentityApi> mobile,
            ParamApi params) {
        this.db = db;
        this.json = json;
        this.current = current;
        this.users = users;
        this.org = org;
        this.scope = scope;
        this.rights = rights;
        this.access = access;
        this.clock = clock;
        this.audit = audit;
        this.notify = notify;
        this.mobile = mobile;
        this.params = params;
    }

    public record Owner(UUID org, String specialty, String domain, UUID equipment, UUID unit) {}

    public record Row(
            String kind,
            UUID id,
            int version,
            UUID author,
            Owner owner,
            UUID parent,
            String key,
            String title,
            String status,
            String body,
            LocalDate original,
            BigDecimal hours,
            LocalDate start,
            LocalDate end,
            UUID order,
            UUID target,
            OffsetDateTime created) {
        public UUID equipment() {
            return owner.equipment();
        }

        public boolean is(String state) {
            return status.equals(state);
        }
    }

    static BizException absent() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    static BizException conflict() {
        return new BizException(CommonErrors.VERSION_CONFLICT);
    }

    static BizException bad() {
        return new BizException(CommonErrors.BAD_REQUEST);
    }

    static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    static void check(boolean valid) {
        if (!valid) throw bad();
    }

    static void expect(boolean valid) {
        if (!valid) throw conflict();
    }

    static Owner of(EquipmentRef e) {
        if (e.ownerOrgId() == null) throw absent();
        return new Owner(e.ownerOrgId(), e.specialtyCode(), e.domainCode(), e.id(), e.unitId());
    }

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public LocalDate today() {
        return LocalDate.now(clock.withZone(ZONE));
    }

    public OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    public int parameter(String key) {
        int n = params.requiredInteger("pm." + key);
        check(n >= 0);
        return n;
    }

    public boolean active(UUID user) {
        var ref = users.user(user).filter(UserRef::active).orElse(null);
        return ref != null
                && ref.personId() != null
                && ref.orgUnitId() != null
                && "ACTIVE".equals(org.person(ref.personId()).status())
                && org.currentPostOrgUnitIds(ref.personId()).contains(ref.orgUnitId())
                && (ref.restrictedOrgId() == null || ref.orgUnitId().equals(ref.restrictedOrgId()));
    }

    public CurrentUser user() {
        var u = current.current();
        if (u.mustChangePassword()
                || !active(u.id())
                || users.user(u.id())
                        .filter(
                                r ->
                                        r.personId().equals(u.personId())
                                                && r.orgUnitId().equals(u.orgUnitId()))
                        .isEmpty()
                || u.deviceId() != null && !mobile.getObject().currentUserWithinTerminalScope())
            throw denied();
        return u;
    }

    public UUID actor() {
        return user().id();
    }

    public Owner own() {
        return new Owner(user().orgUnitId(), null, null, null, null);
    }

    boolean projectApplicant(UUID id) {
        return rights.has(id, "project:project:view") && rights.has(id, "project:project:apply");
    }

    public boolean has(UUID id, String right) {
        return rights.has(id, "pm:" + right);
    }

    public UUID require(String right) {
        var who = actor();
        if (!has(who, right)) throw denied();
        return who;
    }

    public static String doc(String kind) {
        return switch (kind) {
            case "PLAN" -> "MAINT_PLAN";
            case "BACKLOG" -> "PM_BACKLOG";
            case "PROC", "PM_DEFERRAL", "PLAN_CHANGE" -> kind;
            default -> "PM_" + kind;
        };
    }

    public boolean allows(UUID user, String kind, UUID id, Owner o, boolean write) {
        var owned =
                new DocumentScope(
                        Set.of(o.org()),
                        o.specialty(),
                        o.domain(),
                        true,
                        o.specialty() != null,
                        o.domain() != null);
        return scope.scopeOf(user, doc(kind), write).includesDocument(id, owned, write)
                && (o.equipment() == null
                        || rights.has(user, "asset:equipment:view")
                                && scope.canReadForDelivery(user, "EQUIPMENT", o.equipment()));
    }

    public boolean visible(Row row, boolean write) {
        return allows(actor(), row.kind, row.id, row.owner, write)
                && (row.equipment() == null || access.canRead("EQUIPMENT", row.equipment()));
    }

    public void guard(Row row, boolean write) {
        if (!visible(row, write)) throw absent();
    }

    public void mutex(String key) {
        db.query("select pg_advisory_xact_lock(hashtextextended(?,0))", rs -> {}, "pm/" + key);
    }

    public String encode(Object value) {
        return json.writeValueAsString(value);
    }

    public <T> T body(Row row, Class<T> type) {
        return json.readValue(row.body, type);
    }

    static final org.springframework.jdbc.core.RowMapper<Row> MAPPER =
            (q, n) ->
                    new Row(
                            q.getString("kind"),
                            q.getObject("id", UUID.class),
                            q.getInt("version"),
                            q.getObject("created_by", UUID.class),
                            new Owner(
                                    q.getObject("owner_org_id", UUID.class),
                                    q.getString("specialty_code"),
                                    q.getString("domain_code"),
                                    q.getObject("equipment_id", UUID.class),
                                    q.getObject("unit_id", UUID.class)),
                            q.getObject("parent_id", UUID.class),
                            q.getString("source_key"),
                            q.getString("title"),
                            q.getString("status"),
                            q.getString("body"),
                            q.getObject("original_date", LocalDate.class),
                            q.getBigDecimal("original_hours"),
                            q.getObject("planned_date", LocalDate.class),
                            q.getObject("finish_date", LocalDate.class),
                            q.getObject("wo_id", UUID.class),
                            q.getObject("assigned_to", UUID.class),
                            q.getObject("created_at", OffsetDateTime.class));

    public Row raw(String kind, UUID id, boolean lock) {
        var sql =
                lock
                        ? "select * from pm.entry where kind=? and id=? for update"
                        : "select * from pm.entry where kind=? and id=?";
        return db.query(sql, MAPPER, kind, id).stream().findFirst().orElseThrow(PmStore::absent);
    }

    public Row get(String kind, UUID id, boolean write) {
        var row = raw(kind, id, write);
        guard(row, write);
        return row;
    }

    public List<Row> rows(String kind, UUID parent) {
        return db.query(
                "select * from pm.entry where kind=? and (?::uuid is null or parent_id=?) order by created_at,id",
                MAPPER,
                kind,
                parent,
                parent);
    }

    public List<Row> byOrder(UUID id) {
        return db.query(
                "select * from pm.entry where wo_id=? order by kind,id for update", MAPPER, id);
    }

    public Optional<Row> find(String kind, String key) {
        return db
                .query("select * from pm.entry where kind=? and source_key=?", MAPPER, kind, key)
                .stream()
                .findFirst();
    }

    public Row add(
            String kind,
            Owner owner,
            UUID parent,
            String key,
            String title,
            String status,
            Object payload,
            LocalDate date,
            LocalDate end,
            BigDecimal hours,
            UUID actor) {
        var now = now();
        var row =
                db.queryForObject(
                        """
                insert into pm.entry(kind,created_at,created_by,updated_at,updated_by,owner_org_id,specialty_code,
                domain_code,equipment_id,unit_id,parent_id,source_key,title,status,body,original_date,planned_date,finish_date,original_hours)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?,?) returning *
                """,
                        MAPPER,
                        kind,
                        now,
                        actor,
                        now,
                        actor,
                        owner.org,
                        owner.specialty,
                        owner.domain,
                        owner.equipment,
                        owner.unit,
                        parent,
                        key == null ? UUID.randomUUID().toString() : key,
                        title,
                        status,
                        encode(payload),
                        date,
                        date,
                        end,
                        hours);
        log(row, "create", actor);
        return row;
    }

    public Row save(
            Row row,
            String status,
            Object payload,
            LocalDate start,
            LocalDate end,
            UUID order,
            UUID target,
            UUID actor,
            String action) {
        var result =
                db
                        .query(
                                """
                update pm.entry set status=?,body=coalesce(?::jsonb,body),planned_date=?,finish_date=?,wo_id=?,assigned_to=?,
                updated_by=?,updated_at=?,version=version+1 where kind=? and id=? and version=? returning *
                """,
                                MAPPER,
                                status,
                                payload == null ? null : encode(payload),
                                start,
                                end,
                                order,
                                target,
                                actor,
                                now(),
                                row.kind,
                                row.id,
                                row.version)
                        .stream()
                        .findFirst()
                        .orElseThrow(PmStore::conflict);
        log(result, action, actor);
        return result;
    }

    public Row move(Row row, String status, UUID order, UUID target, UUID actor, String action) {
        return save(row, status, null, row.start, row.end, order, target, actor, action);
    }

    public Row state(Row row, String status, UUID actor) {
        return move(row, status, row.order, row.target, actor, status);
    }

    void log(Row row, String action, UUID who) {
        db.update(
                """
                insert into pm.history(kind,subject,version,actor,at_time,action,snapshot)
                select kind,id,version,?,updated_at,?,to_jsonb(e) from pm.entry e where kind=? and id=?
                """,
                who,
                action,
                row.kind,
                row.id);
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "pm." + row.kind.toLowerCase(Locale.ROOT) + ".changed",
                        "pm",
                        doc(row.kind),
                        row.id,
                        who,
                        null,
                        "维护记录变更",
                        Map.of("status", row.status, "version", row.version)));
    }

    public void notice(Row row, String permission, String topic, String title, UUID recipient) {
        if (recipient != null
                && active(recipient)
                && has(recipient, permission)
                && allows(recipient, row.kind, row.id, row.owner, false)
                && db.update(
                                "insert into pm.notice values(?,?,?,?) on conflict do nothing",
                                row.id,
                                topic + "/" + row.version,
                                recipient,
                                now())
                        == 1)
            notify.publish(
                    new NotifyCommand(
                            recipient, "pm." + topic, "TODO", title, "请登录预防维护核对当前任务。", null, null));
    }

    public PmView view(Row e, List<String> actions) {
        guard(e, false);
        var data = (tools.jackson.databind.node.ObjectNode) json.readTree(e.body);
        var parent = e.parent;
        String title = e.title;
        if ("ITEM".equals(e.kind)) {
            data.put("specialty", e.owner.specialty);
            title = body(e, ScheduleLine.class).item().work().title();
            if (e.is("DONE")) {
                var action =
                        db.queryForObject(
                                "select action from pm.history where kind=? and subject=? and version=?",
                                String.class,
                                e.kind,
                                e.id,
                                e.version);
                if (action != null && action.startsWith("close/")) {
                    var day = LocalDate.parse(action.substring(6));
                    data.put("closedOn", day.toString());
                    data.put("onTime", !day.isAfter(e.end));
                }
            }
        }
        if ("BACKLOG".equals(e.kind)) {
            var source = e.key.split("/", 2)[0];
            data.put("sourceType", source);
            if ("WO".equals(source)) {
                if (!rights.has(actor(), "maint:wo:view") || !access.canRead("WO", parent))
                    parent = null;
            } else if ("DUE".equals(source)) {
                if (!has(actor(), "due:view") || !visible(raw("DUE", parent, false), false))
                    parent = null;
            } else if ("PREDICTIVE".equals(source)) {
                if (parent == null || forecasts.getObject().reference(parent) == null)
                    parent = null;
            } else parent = null;
        }
        return new PmView(
                e.kind,
                e.id,
                e.version,
                title,
                e.status,
                e.equipment(),
                e.owner.unit,
                parent,
                e.original,
                e.hours,
                e.start,
                e.end,
                e.order != null
                                && rights.has(actor(), "maint:wo:view")
                                && access.canRead("WO", e.order)
                        ? e.order
                        : null,
                e.target,
                data,
                actions);
    }

    public boolean orderRights(UUID actor) {
        return rights.has(actor, "maint:wo:create")
                && rights.has(actor, "maint:wo:view")
                && rights.has(actor, "asset:location:view");
    }
}
