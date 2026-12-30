package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class MaintenanceOrders implements MaintenanceOrderApi {
    private final JdbcTemplate db;
    private final UserScopeApi scopes;
    private final PermissionApi rights;
    private final UserQueryApi users;
    private final OrgQueryApi org;
    private final MaintenanceAssetApi assets;
    private final InspectionAssetApi installations;
    private final NumberingApi numbers;
    private final DictionaryApi dictionary;
    private final RuleEngine rules;
    private final WorkOrderService orders;
    private final Clock clock;
    private final ObjectMapper json;
    private final StateLogApi states;
    private final AuditApi audit;
    private final NotifyApi notify;

    public MaintenanceOrders(
            JdbcTemplate db,
            UserScopeApi scopes,
            PermissionApi rights,
            UserQueryApi users,
            OrgQueryApi org,
            MaintenanceAssetApi assets,
            InspectionAssetApi installations,
            NumberingApi numbers,
            DictionaryApi dictionary,
            RuleEngine rules,
            WorkOrderService orders,
            Clock clock,
            ObjectMapper json,
            StateLogApi states,
            AuditApi audit,
            NotifyApi notify) {
        this.db = db;
        this.scopes = scopes;
        this.rights = rights;
        this.users = users;
        this.org = org;
        this.assets = assets;
        this.installations = installations;
        this.numbers = numbers;
        this.dictionary = dictionary;
        this.rules = rules;
        this.orders = orders;
        this.clock = clock;
        this.json = json;
        this.states = states;
        this.audit = audit;
        this.notify = notify;
    }

    private boolean eligible(UUID user) {
        var account = users.user(user).filter(UserRef::active).orElse(null);
        return account != null
                && account.personId() != null
                && account.orgUnitId() != null
                && "ACTIVE".equals(org.person(account.personId()).status())
                && org.currentPostOrgUnitIds(account.personId()).contains(account.orgUnitId())
                && (account.restrictedOrgId() == null
                        || account.restrictedOrgId().equals(account.orgUnitId()))
                && List.of(
                                "maint:wo:view",
                                "maint:wo:create",
                                "asset:equipment:view",
                                "asset:location:view")
                        .stream()
                        .allMatch(code -> rights.has(user, code));
    }

    public WorkOrderApi.Result createAndSubmit(Order plan) {
        var actor = plan.creator();
        if (!Set.of("PM", "PLANNED").contains(plan.type())
                || plan.tasks().isEmpty()
                || !eligible(actor)) throw denied();
        var e = assets.locked(actor, plan.equipment()).orElseThrow(WorkOrderService::absent);
        if (e.locationId() == null
                || e.ownerOrgId() == null
                || e.usageBlocked()
                || !Set.of("RUNNING", "STANDBY").contains(e.useStatus())
                || !scopes.canReadForDelivery(actor, "ASSET_LOCATION", e.locationId()))
            throw stale();
        var installation = installations.lockInstallation(e.id(), e.locationId());
        var scope =
                new DocumentScope(
                        Set.of(e.ownerOrgId()),
                        e.specialtyCode(),
                        e.domainCode(),
                        true,
                        true,
                        true);
        var id = db.queryForObject("select uuidv7()", UUID.class);
        if (!scopes.scopeOf(actor, "WO", true).includesDocument(id, scope, true)) throw absent();
        var config =
                db.queryForList(
                        """
            select default_priority,number_rule_code from maint.wo_type where code=? and enabled and not failure_counted
            """,
                        plan.type());
        if (config.size() != 1) throw missing("非故障工单类型与编号");
        var priority = (String) config.getFirst().get("default_priority");
        dictionary.requireEnabledForReference("WO_PRIORITY", priority);
        var pin = rules.pin(RULES);
        if (!pin.keySet().containsAll(RULES)) throw missing("工单规则版本");
        var source = "PM".equals(plan.type()) ? "PM" : "PLAN";
        var number =
                numbers.next(
                        (String) config.getFirst().get("number_rule_code"),
                        Map.of("wo.type", plan.type()));
        var now = OffsetDateTime.now(clock);
        var refs = json.writeValueAsString(pin);
        var account = users.user(actor).orElseThrow(WorkOrderService::absent);
        db.update(
                """
            insert into maint.work_order(id,created_at,created_by,updated_at,updated_by,doc_no,status,wo_type_code,
              priority_code,source_type,applicant_id,applicant_org_id,equipment_id,location_id,installation_id,occurred_at,
              equipment_code,tag_no,owner_org_id,specialty_code,domain_code,pinned,symptom,failure_counted)
            values(?,?,?,?,?,?,'DRAFT',?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb,?,false)
            """,
                id,
                now,
                actor,
                now,
                actor,
                number,
                plan.type(),
                priority,
                source,
                actor,
                account.orgUnitId(),
                e.id(),
                e.locationId(),
                installation,
                now,
                e.equipCode(),
                e.tagNo(),
                e.ownerOrgId(),
                e.specialtyCode(),
                e.domainCode(),
                refs,
                plan.tasks().getFirst().title());
        db.update(
                "insert into maint.wo_maintenance values(?,?,?::jsonb,?,?)",
                id,
                plan.key(),
                json.writeValueAsString(plan),
                now,
                actor);
        log(id, 0, actor, now, null, "DRAFT", "create", refs, null, Map.of("source", plan.key()));
        var values = new HashMap<String, Object>();
        values.put("wo.type", plan.type());
        values.put("wo.priority", priority);
        values.put("wo.source", source);
        values.put("wo.ownerOrgId", e.ownerOrgId());
        values.put("equipment.specialtyCode", e.specialtyCode());
        values.put("equipment.specialEquipment", e.specialEquipment());
        if (e.criticality() != null) values.put("equipment.criticality", e.criticality());
        if (e.unitId() != null) values.put("location.unitId", e.unitId());
        var facts = new Facts(values);
        var stage =
                rules.evaluateAndLog("MAINT_STAGE", pin.get("MAINT_STAGE"), facts, "WO", id)
                        .outputs();
        var boundary =
                rules.evaluateAndLog(
                                "MAINT_PROJECT_BOUNDARY",
                                pin.get("MAINT_PROJECT_BOUNDARY"),
                                facts,
                                "WO",
                                id)
                        .outputs();
        // Q-604 只进入真实确认岗，不替属地确认停机、费用或维修方式。
        for (String k : List.of("TERRITORY_CONFIRM", "EVALUATION", "APPROVAL", "ACCEPTANCE"))
            if (!(stage.get(k) instanceof Boolean)) throw missing(k);
        if (!"NONE".equals(boundary.get("action"))
                || !Boolean.TRUE.equals(stage.get("TERRITORY_CONFIRM"))
                || !Boolean.TRUE.equals(stage.get("EVALUATION")))
            return new WorkOrderApi.Result(id, number, 0, "DRAFT");
        var sla =
                rules.evaluateAndLog("MAINT_SLA", pin.get("MAINT_SLA"), facts, "WO", id).outputs();
        if (!(sla.get("responseMin") instanceof Number response)
                || response.longValue() <= 0
                || !(sla.get("pauseStopsClock") instanceof Boolean stops)) throw missing("响应规则");
        Number hours = (Number) sla.get("completeHours"),
                lead = (Number) sla.get("remindBeforeMin");
        if (hours != null && hours.longValue() <= 0
                || lead != null && (lead.longValue() < 0 || lead.longValue() > Integer.MAX_VALUE))
            throw stale();
        db.update(
                """
            update maint.work_order set status='PENDING_TERRITORY',version=1,submitted_at=?,response_due_at=?,
            finish_due_at=?,remind_before_min=? where id=?
            """,
                now,
                now.plusMinutes(response.longValue()),
                hours == null ? null : now.plusHours(hours.longValue()),
                lead == null ? null : lead.intValue(),
                id);
        var event =
                log(
                        id,
                        1,
                        actor,
                        now,
                        "DRAFT",
                        "PENDING_TERRITORY",
                        "submit",
                        refs,
                        stops,
                        Map.of("source", plan.key()));
        notify.publishEvent(
                new NotifyEventCommand(
                        event,
                        "maint.work-order.submitted",
                        Map.of("ownerOrgId", e.ownerOrgId()),
                        "WO",
                        id));
        return new WorkOrderApi.Result(id, number, 1, "PENDING_TERRITORY");
    }

    private UUID log(
            UUID id,
            int version,
            UUID actor,
            OffsetDateTime now,
            String from,
            String to,
            String action,
            String refs,
            Boolean stops,
            Map<String, Object> detail) {
        var event =
                db.queryForObject(
                        """
            insert into maint.wo_action(wo_id,version,action,actor,acted_at,from_state,to_state,details,pause_stops_clock)
            values(?,?,?,?,?,?,?,?::jsonb,?) returning id
            """,
                        UUID.class,
                        id,
                        version,
                        action,
                        actor,
                        now,
                        from,
                        to,
                        json.writeValueAsString(detail),
                        stops);
        states.append(
                new StateLogEntry(
                        "WO", id, from, to, action, false, false, null, actor, null, refs, now));
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "maint.wo." + action,
                        "maint",
                        "WO",
                        id,
                        actor,
                        null,
                        "维护来源工单",
                        Map.of("version", version, "status", to)));
        return event;
    }

    public Origin origin(UUID id) {
        var actor = orders.actor().userId();
        orders.load(id, false);
        return db.queryForObject(
                """
            select w.backlog_id,m.original from maint.work_order w left join maint.wo_maintenance m on w.id=m.wo_id where w.id=?
            """,
                (q, n) -> {
                    var backlog = q.getObject(1, UUID.class);
                    if (backlog != null
                            && (!rights.has(actor, "pm:backlog:view")
                                    || !scopes.canReadForDelivery(actor, "PM_BACKLOG", backlog)))
                        backlog = null;
                    return new Origin(
                            backlog,
                            q.getString(2) == null
                                    ? null
                                    : json.readValue(q.getString(2), Order.class));
                },
                id);
    }

    public boolean inProgress(UUID equipment) {
        var u = orders.actor();
        if (!rights.has(u.userId(), "maint:wo:view")
                || !scopes.canReadForDelivery(u.userId(), "EQUIPMENT", equipment)) throw absent();
        return db
                .queryForList(
                        """
            select id from maint.work_order where equipment_id=? and status in
            ('IN_PROGRESS','PAUSED','SUSPENDED','PENDING_ACCEPTANCE','PENDING_FEEDBACK','REWORK')
            """,
                        UUID.class,
                        equipment)
                .stream()
                .anyMatch(id -> scopes.canReadForDelivery(u.userId(), "WO", id));
    }

    public boolean cancellable(UUID id, UUID actor) {
        if (!eligible(actor)) return false;
        return db
                .query(
                        """
            select w.owner_org_id,w.specialty_code,w.domain_code,w.equipment_id,w.location_id
            from maint.work_order w join maint.wo_maintenance m on w.id=m.wo_id where w.id=? and w.applicant_id=?
              and w.status in ('PENDING_TERRITORY','PENDING_EVALUATION','PENDING_DISPATCH','PENDING_TAKE','PREPARING')
              and not exists(select 1 from maint.wo_execution x where x.wo_id=w.id)
              and not exists(select 1 from maint.wo_action a where a.wo_id=w.id and a.action in ('start','record-completion','record-side-materials','qc'))
            for update of w
            """,
                        (q, n) ->
                                scopes.scopeOf(actor, "WO", true)
                                                .includesDocument(
                                                        id,
                                                        new DocumentScope(
                                                                Set.of(q.getObject(1, UUID.class)),
                                                                q.getString(2),
                                                                q.getString(3),
                                                                true,
                                                                true,
                                                                true),
                                                        true)
                                        && scopes.canReadForDelivery(
                                                actor, "EQUIPMENT", q.getObject(4, UUID.class))
                                        && scopes.canReadForDelivery(
                                                actor,
                                                "ASSET_LOCATION",
                                                q.getObject(5, UUID.class)),
                        id,
                        actor)
                .stream()
                .anyMatch(Boolean.TRUE::equals);
    }

    public void cancel(UUID id, UUID actor, UUID approval, String reason) {
        if (approval == null || blank(reason) || !cancellable(id, actor)) throw stale();
        var row =
                db.queryForMap(
                        "select status,pinned::text as pins,version from maint.work_order where id=?",
                        id);
        var now = OffsetDateTime.now(clock);
        db.update(
                "update maint.work_order set status='CANCELLED',version=version+1,updated_by=?,updated_at=? where id=?",
                actor,
                now,
                id);
        log(
                id,
                (Integer) row.get("version") + 1,
                actor,
                now,
                (String) row.get("status"),
                "CANCELLED",
                "cancel",
                (String) row.get("pins"),
                null,
                Map.of("approval", approval, "reason", reason));
    }

    public Optional<OffsetDateTime> completion(Progress event) {
        if (!"CLOSED".equals(event.status()) || !proven(event)) return Optional.empty();
        return db
                .queryForList(
                        """
            select completed_at from maint.work_order where id=? and version=? and status='CLOSED'
            and completed_at is not null and completed_at<=closed_at and closed_at<=?
            """,
                        OffsetDateTime.class,
                        event.id(),
                        event.version(),
                        event.at())
                .stream()
                .findFirst();
    }

    public boolean proven(Progress event) {
        return !db.queryForList(
                        """
            select w.id from maint.work_order w join maint.wo_action a on a.wo_id=w.id and a.version=w.version
              join maint.wo_maintenance m on m.wo_id=w.id
            where w.id=? and w.equipment_id=? and w.status=? and w.version=? and a.to_state=w.status and a.acted_at=?
            """,
                        UUID.class,
                        event.id(),
                        event.equipment(),
                        event.status(),
                        event.version(),
                        event.at())
                .isEmpty();
    }
}
