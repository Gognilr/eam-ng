package com.plant.eam.permit.app;

import static com.plant.eam.permit.domain.PermitRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.feature.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.permit.api.PermitModel.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.EnergyApi.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class PermitStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final CurrentUserApi current;
    private final UserQueryApi users;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final DataScopeChecker scope;
    private final OrgQueryApi org;
    private final MobileIdentityApi mobile;
    private final FeatureGuardApi feature;
    private final Clock clock;
    private final ParamApi params;
    private final AuditApi audit;
    private final PermitSigning signing;
    private final Ids ids;
    private final NotifyApi notify;

    public PermitStore(
            JdbcTemplate db,
            ObjectMapper json,
            CurrentUserApi current,
            UserQueryApi users,
            PermissionApi rights,
            UserScopeApi scopes,
            DataScopeChecker scope,
            OrgQueryApi org,
            MobileIdentityApi mobile,
            FeatureGuardApi feature,
            Clock clock,
            ParamApi params,
            AuditApi audit,
            PermitSigning signing,
            Ids ids,
            NotifyApi notify) {
        this.db = db;
        this.json = json;
        this.current = current;
        this.users = users;
        this.rights = rights;
        this.scopes = scopes;
        this.scope = scope;
        this.org = org;
        this.mobile = mobile;
        this.feature = feature;
        this.clock = clock;
        this.params = params;
        this.audit = audit;
        this.signing = signing;
        this.ids = ids;
        this.notify = notify;
    }

    public Instant now() {
        return clock.instant();
    }

    public OffsetDateTime time(Instant t) {
        return t.atZone(SITE).toOffsetDateTime();
    }

    public static BizException hidden() {
        return new BizException(CommonErrors.NOT_FOUND);
    }

    public static BizException denied() {
        return new BizException(CommonErrors.ACCESS_DENIED);
    }

    public CurrentUser actor() {
        var u = current.current();
        var account = users.user(u.id()).filter(UserRef::active).orElseThrow(PermitStore::denied);
        if (u.mustChangePassword()
                || u.personId() == null
                || u.orgUnitId() == null
                || !u.personId().equals(account.personId())
                || !u.orgUnitId().equals(account.orgUnitId())
                || !org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId())
                || !"ACTIVE".equals(org.person(u.personId()).status())
                || account.restrictedOrgId() != null
                        && !u.orgUnitId().equals(account.restrictedOrgId())
                || u.deviceId() != null && !mobile.currentUserWithinTerminalScope()) throw denied();
        return u;
    }

    public boolean hasRight(CurrentUser u, String perm) {
        return rights.has(u.id(), "permit:" + perm);
    }

    public CurrentUser view() {
        var u = actor();
        if (!hasRight(u, "permit:view")) throw denied();
        return u;
    }

    public boolean enabled() {
        return feature.enabledForWrite("permit");
    }

    public PermitPolicy policy() {
        return json.readValue(params.requiredValue("permit.policy"), PermitPolicy.class);
    }

    public void allowNew(CurrentUser u, EquipmentRef e) {
        if (!scopes.scopeOf(u.id(), "PERMIT", true)
                .includesDocument(
                        null,
                        new DocumentScope(
                                Set.of(e.ownerOrgId()),
                                e.specialtyCode(),
                                e.domainCode(),
                                true,
                                true,
                                true),
                        true)) throw hidden();
    }

    public boolean writableBy(CurrentUser u, UUID id) {
        return scopes.scopeOf(u.id(), "PERMIT", true)
                .includesDocument(id, signing.scopeOf(id).orElseThrow(PermitStore::hidden), true);
    }

    public UUID order(UUID id) {
        scope.requireRead("PERMIT", id);
        return db
                .query(
                        "select order_id from permit.permit where id=?",
                        (r, n) -> r.getObject(1, UUID.class),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(PermitStore::hidden);
    }

    public PermitFile load(UUID id, boolean write) {
        if (!signing.canRead(view().id(), id)) throw hidden();
        if (write) scope.requireWrite("PERMIT", id);
        return db
                .query(
                        write
                                ? "select payload,frozen from permit.permit where id=? for update"
                                : "select payload,frozen from permit.permit where id=? for share",
                        this::decode,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(PermitStore::hidden);
    }

    private PermitFile decode(java.sql.ResultSet r, int row) throws java.sql.SQLException {
        var f = json.readValue(r.getString(1), PermitFile.class);
        f.frozen = r.getBoolean(2);
        return f;
    }

    public List<PermitFile> byOrder(UUID order) {
        scope.requireRead("WO", order);
        return db.query(
                "select payload,frozen from permit.permit where order_id=? order by id for share",
                this::decode,
                order);
    }

    public List<PermitFile> visible() {
        var u = view();
        return db
                .queryForList("select id from permit.permit order by updated_at desc", UUID.class)
                .stream()
                .filter(id -> signing.canRead(u.id(), id))
                .map(id -> load(id, false))
                .toList();
    }

    public List<PermitFile> sharing(PermitPlan plan) {
        // 跨范围只得出阻断结论，绝不向请求方返回其他票内容。
        return db.query(
                """
            select payload,frozen from permit.permit
            where exists(select 1 from jsonb_array_elements(payload->'plan'->'points') p
                join jsonb_array_elements(?::jsonb) q on p->>'point'=q->>'point' or
                    (nullif(p->>'circuit','') is not null and p->>'circuit'=q->>'circuit'))
            or (payload->'plan'->'documents') ??| array(select jsonb_array_elements_text(?::jsonb))
            order by id for share
            """,
                this::decode,
                encode(plan.points()),
                encode(plan.documents()));
    }

    public List<PermitFile> contact(EnergyFile f) {
        return db.query(
                """
            select payload,frozen from permit.permit where
                (payload->'plan'->'documents') ?? cast(? as text)
                or exists(select 1 from jsonb_array_elements(payload->'plan'->'points') p
                    where p->>'point'=? or p->>'circuit'=?)
            order by id for share
            """,
                this::decode,
                f.id,
                f.plan.point(),
                f.plan.circuit());
    }

    public boolean compatible(PermitFile f) {
        return !Boolean.TRUE.equals(
                db.queryForObject(
                        """
            select exists(select 1 from permit.permit where id<>? and location_id=? and status in ('ACTIVE','PAUSED')
                and deadline>? and ((payload->'plan'->>'scope')=? or equipment_id=?))
            """,
                        Boolean.class,
                        f.id,
                        f.location,
                        time(now()),
                        f.plan.scope(),
                        f.equipment));
    }

    public UUID replay(UUID operation, String action, Object input) {
        var u = view();
        return db
                .query(
                        """
            select doc_id,actor=? and device is not distinct from cast(? as uuid) and action=? and request=?::jsonb
            from permit.entry where operation=?
            """,
                        (r, n) -> {
                            check(r.getBoolean(2), "同一操作号的人员、终端或内容不一致");
                            return r.getObject(1, UUID.class);
                        },
                        u.id(),
                        u.deviceId(),
                        action,
                        encode(input),
                        operation)
                .stream()
                .findFirst()
                .orElse(null);
    }

    public String encode(Object o) {
        return json.writeValueAsString(o);
    }

    public void create(PermitFile f, EquipmentRef e, String territory, PermitCreate request) {
        var year = day(f.created).getYear();
        var seq =
                db.queryForObject(
                        """
            insert into permit.counter values(?,?,1) on conflict(owner_org_id,year_no)
            do update set seq=permit.counter.seq+1 returning seq
            """,
                        Integer.class,
                        f.owner,
                        year);
        f.id = ids.newId();
        f.number =
                f.policy.prefix()
                        + "-"
                        + territory
                        + "-"
                        + year
                        + "-"
                        + String.format(Locale.ROOT, "%04d", seq);
        String key =
                blind(f.plan)
                        ? f.plan.blind()
                                + "/"
                                + f.plan.works().stream()
                                        .filter(w -> "OPEN".equals(w.type()))
                                        .findFirst()
                                        .orElseThrow()
                                        .grade()
                        : null;
        db.update(
                """
            insert into permit.permit(id,created_at,created_by,updated_at,updated_by,owner_org_id,specialty_code,domain_code,
                location_id,equipment_id,order_id,doc_no,status,deadline,payload,mode,blind_key)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,?)
            """,
                f.id,
                time(f.created),
                f.creator,
                time(f.created),
                f.creator,
                f.owner,
                e.specialtyCode(),
                e.domainCode(),
                f.location,
                f.equipment,
                f.plan.order(),
                f.number,
                f.status,
                time(f.deadline),
                encode(f),
                f.plan.mode(),
                key);
        scope.requireWrite("PERMIT", f.id);
        receipt(f, request.operation(), "create", request, json.valueToTree(f), null, actor());
    }

    private void receipt(
            PermitFile f,
            UUID op,
            String action,
            Object input,
            JsonNode snapshot,
            UUID sign,
            CurrentUser u) {
        db.update(
                """
            insert into permit.entry(doc_id,version,operation,actor,device,action,request,snapshot,signature_id,recorded_at)
            values(?,?,?,?,?,?,?::jsonb,?::jsonb,?,?)
            """,
                f.id,
                f.version,
                op,
                u == null ? null : u.id(),
                u == null ? null : u.deviceId(),
                action,
                encode(input),
                encode(snapshot),
                sign,
                time(now()));
        check(
                audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "permit." + action,
                                        "permit",
                                        "PERMIT",
                                        f.id,
                                        u == null ? null : u.id(),
                                        null,
                                        "作业许可办理",
                                        Map.of("version", f.version, "status", f.status)))
                        != null,
                "审计未落库");
    }

    public void save(PermitFile f, PermitLog log, JsonNode snapshot, CurrentUser u) {
        f.history.add(log);
        f.version++;
        check(
                db.update(
                                """
            update permit.permit set version=?,updated_at=?,updated_by=?,status=?,payload=?::jsonb,frozen=?
            where id=? and version=?
            """,
                                f.version,
                                time(now()),
                                u == null ? null : u.id(),
                                f.status,
                                encode(f),
                                f.frozen,
                                f.id,
                                f.version - 1)
                        == 1,
                "票面已变化，请重新读取");
        receipt(f, log.operation(), log.action(), log.input(), snapshot, log.signature(), u);
        if (log.signature() != null)
            check(signing.verified(log.signature(), u.id(), log.field()), "原文或签名核验失败");
        if (Set.of("PAUSED", "EXPIRED").contains(f.status)) {
            for (UUID recipient : f.recipients)
                notify.publish(
                        new NotifyCommand(
                                recipient,
                                "EXPIRED".equals(f.status)
                                        ? "permit.ticket.expired"
                                        : "permit.permit.suspended",
                                "URGENT",
                                "立即停止作业并撤离",
                                "请核实现场条件与作业许可状态",
                                "PERMIT",
                                f.id));
        }
    }

    @org.springframework.context.event.EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void changed(ModuleToggled event) {
        if ("permit".equals(event.moduleCode()) && enabled() == event.enabled()) {
            db.update(
                    """
                update permit.permit set frozen=true where status not in ('RETURNED','CANCELLED','CLOSED')
                    or (status in ('CANCELLED','CLOSED') and jsonb_array_length(payload->'plan'->'points')>0
                    and not exists(select 1 from permit.entry e where e.doc_id=permit.permit.id and action in ('released','external-close')))
                """);
        }
    }

    public UUID next() {
        return ids.newId();
    }

    public JsonNode tree(Object o) {
        return json.valueToTree(o);
    }

    public PermitPlan plan(JsonNode value) {
        return json.treeToValue(value, PermitPlan.class);
    }

    public List<PermitFile> pending(boolean enabled) {
        return db.query(
                """
            select payload,frozen from permit.permit where (mode<>'INTERNAL' or ?) and not frozen
            and (status='ACTIVE' or (status in ('DRAFT','BACKUP','SIGNING','PREPARE','ISSUED','PAUSED','UNFINISHED') and deadline<=?))
            order by id for update
            """,
                this::decode,
                enabled,
                time(now()));
    }

    @org.springframework.context.event.EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void interrupted(EnergyApi.Interrupted event) {
        var affected =
                db.query(
                        """
            select payload,frozen from permit.permit where status='ACTIVE'
                and (payload->'plan'->'documents') ?? cast(? as text) order by id for update
            """,
                        this::decode,
                        event.document());
        for (var f : affected) {
            PermitFlow.pause(f, event.occurredAt());
            var op = next();
            var input =
                    new PermitInput(
                            op,
                            f.version,
                            event.document().toString(),
                            "关联专业单据中断或执行异常",
                            "STOP",
                            null,
                            null,
                            null,
                            event.occurredAt(),
                            null,
                            List.of(),
                            null,
                            null,
                            null,
                            null,
                            false,
                            null);
            save(
                    f,
                    new PermitLog(
                            op,
                            "energy-stop",
                            null,
                            null,
                            null,
                            now(),
                            null,
                            null,
                            input,
                            f.shift,
                            "STOP"),
                    tree(input),
                    null);
        }
    }
}
