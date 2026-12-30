package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ComplianceRules.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.pm.api.*;
import com.plant.eam.schedule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.Compliance.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "原件按组织、专业、域及实物复核，后台限已绑定来源")
public class CompliancePlans
        implements com.plant.eam.schedule.spi.DueHandler,
                com.plant.eam.asset.spi.EquipmentUsageGuard {
    private final InspectionRegisterApi identity;
    private final ComplianceStore store;
    private final JdbcTemplate db;
    private final AssetReferenceLockApi assets;
    private final ObjectProvider<SpecialRegistrationApi> registry;
    private final OrgQueryApi org;
    private final ObjectMapper json;
    private final ObjectProvider<ScheduleApi> scheduler;
    private final ComplianceBacklogApi pool;
    private final NotifyApi notices;
    private final Ids ids;
    private final FeatureFlagApi flags;

    public CompliancePlans(
            InspectionRegisterApi identity,
            ComplianceStore store,
            JdbcTemplate db,
            AssetReferenceLockApi assets,
            ObjectProvider<SpecialRegistrationApi> registry,
            OrgQueryApi org,
            ObjectMapper json,
            ObjectProvider<ScheduleApi> scheduler,
            ComplianceBacklogApi pool,
            NotifyApi notices,
            Ids ids,
            FeatureFlagApi flags) {
        this.identity = identity;
        this.store = store;
        this.db = db;
        this.assets = assets;
        this.registry = registry;
        this.org = org;
        this.json = json;
        this.scheduler = scheduler;
        this.pool = pool;
        this.notices = notices;
        this.ids = ids;
        this.flags = flags;
    }

    private static final String TYPE = "COMPLIANCE";

    public String ownerType() {
        return TYPE;
    }

    private void validate(Definition d, boolean template) {
        require(
                Set.of(
                                "SE_SELF_CHECK",
                                "SE_INSPECTION",
                                "METER_VERIFY",
                                "SV_CALIBRATION",
                                "RD_REPLACE",
                                "INST_CALIBRATION")
                        .contains(d.kind()));
        require(!template || d.kind().startsWith("SE_"));
        require(!d.banApplicable() || periodic(d));
        require("ACTIVE".equals(org.unit(d.responsible()).status()));
        require(d.shutdown() == null || Set.of("UNIT", "SWITCH").contains(d.shutdown().stop()));
        require(meter(d) == (d.meter() != null));
        if (annual(d)) require(!d.outsourced());
        if (meter(d)) {
            var p = d.meter();
            require(
                    switch (p.grade()) {
                        case "A" -> "VERIFICATION".equals(p.method()) && d.outsourced();
                        case "B" -> "CALIBRATION".equals(p.method());
                        case "C" ->
                                Set.of("PRE_USE", "ONCE").contains(p.method())
                                        && d.months() == null
                                        && (!"PRE_USE".equals(p.method()) || !d.outsourced());
                        default -> false;
                    });
        }
    }

    public ComplianceTask enroll(Enrollment c) {
        var d = c.definition();
        UUID actor = store.web("compliance:edit").id();
        if ((c.forClass() || d.banApplicable() || d.kind().startsWith("SE_"))
                        && !store.has(actor, "se:config")
                || meter(d) && !store.has(actor, "meter:edit")) throw denied();
        var prior = store.replay(c.operation(), "enroll", c);
        if (prior != null) return store.task(prior, true);
        validate(d, c.forClass());
        var e = assets.lockEquipment(c.equipment());
        store.writable(actor, e);
        require(active(e.useStatus()));
        var reg = d.kind().startsWith("SE_") ? registry.getObject().get(e.id()) : null;
        if (reg != null) require(e.specialEquipment() && text(reg.registerCode()));
        if (d.banApplicable()) require(canBan(e.id()));
        UUID policy = null;
        if (c.forClass()) {
            policy =
                    db.queryForObject(
                            """
                insert into specialty.cycle_policy(created_at,created_by,updated_at,updated_by,class_id,owner_org_id,
                specialty_code,domain_code,item_type,sub_type,definition)
                values(?,?,?,?,?,?,?,?,?,?,cast(? as jsonb)) returning id
                """,
                            UUID.class,
                            store.now(),
                            actor,
                            store.now(),
                            actor,
                            e.classId(),
                            e.ownerOrgId(),
                            e.specialtyCode(),
                            e.domainCode(),
                            d.kind(),
                            d.subType(),
                            json.writeValueAsString(d));
        }
        UUID id = create(e, d, c.firstDue(), actor, reg, policy);
        store.save(c.operation(), id, "enroll", c);
        return store.task(id, true);
    }

    private boolean canBan(UUID equipment) {
        var kind = identity.registrationKind(equipment);
        return "LIFTING".equals(kind) || "FACTORY_VEHICLE".equals(kind);
    }

    @EventListener
    public void registered(RegistrationRecorded event) {
        if (db.queryForObject("select count(*) from specialty.cycle_policy", Integer.class) == 0)
            return;
        var e = assets.lockEquipment(event.equipment());
        if (!active(e.useStatus()) || !e.specialEquipment()) return;
        var reg = registry.getObject().get(e.id());
        expect(reg.id().equals(event.registration()) && reg.version() == event.version());
        if (!text(reg.registerCode())) return;
        db.query(
                """
            select p.* from specialty.cycle_policy p where class_id=? and owner_org_id=? and specialty_code=? and domain_code=?
            and not exists(select 1 from specialty.compliance_item i where i.equipment_id=? and p.item_type=i.item_type
            and p.sub_type=i.sub_type) order by p.id
            """,
                rs -> {
                    UUID creator = rs.getObject("created_by", UUID.class);
                    var d = json.readValue(rs.getString("definition"), Definition.class);
                    if (!store.has(creator, "se:config")
                            || !store.has(creator, "compliance:edit")
                            || !store.allows(
                                    creator,
                                    null,
                                    e.ownerOrgId(),
                                    e.specialtyCode(),
                                    e.domainCode(),
                                    true)) return;
                    if (initial(d, null, reg) != null && (!d.banApplicable() || canBan(e.id()))) {
                        var task = create(e, d, null, creator, reg, rs.getObject("id", UUID.class));
                        store.audit(task, "registration", null);
                    }
                },
                e.classId(),
                e.ownerOrgId(),
                e.specialtyCode(),
                e.domainCode(),
                e.id());
    }

    private LocalDate initial(Definition d, LocalDate first, SpecialRegistrationRef r) {
        if (periodic(d) && r.nextInspectionDate() != null) return r.nextInspectionDate();
        return first != null
                ? first
                : r != null && r.lastInspectionDate() != null
                        ? next(r.lastInspectionDate(), null, d.months())
                        : null;
    }

    private UUID create(
            EquipmentRef e,
            Definition d,
            LocalDate first,
            UUID actor,
            SpecialRegistrationRef reg,
            UUID policy) {
        var due = initial(d, first, reg);
        require(due != null);
        var item = ids.newId();
        var rule =
                d.months() == null
                        ? null
                        : scheduler
                                .getObject()
                                .upsertRule(
                                        new RecurrenceRuleSpec(
                                                TYPE,
                                                item,
                                                "EQUIPMENT",
                                                e.id(),
                                                "TIME",
                                                "FIXED",
                                                d.months(),
                                                "MONTH",
                                                null,
                                                null,
                                                null,
                                                null,
                                                due,
                                                due,
                                                null,
                                                false,
                                                null,
                                                true));
        expect(
                db.update(
                                """
            insert into specialty.compliance_item(id,created_at,created_by,updated_at,updated_by,equipment_id,equipment_code,
            equipment_name,class_id,location_id,unit_id,owner_org_id,specialty_code,domain_code,registration_id,register_code,
            registration_version,policy_id,item_type,sub_type,definition,resp_org_id,meter_no,rule_id,next_due,enabled)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,cast(? as jsonb),?,?,?,?,true)
            on conflict do nothing
            """,
                                item,
                                store.now(),
                                actor,
                                store.now(),
                                actor,
                                e.id(),
                                e.equipCode(),
                                e.name(),
                                e.classId(),
                                e.locationId(),
                                e.unitId(),
                                e.ownerOrgId(),
                                e.specialtyCode(),
                                e.domainCode(),
                                reg == null ? null : reg.id(),
                                reg == null ? null : reg.registerCode(),
                                reg == null ? null : reg.version(),
                                policy,
                                d.kind(),
                                d.subType(),
                                json.writeValueAsString(d),
                                d.responsible(),
                                meter(d) ? d.meter().number() : null,
                                rule,
                                due)
                        == 1);
        return plan(item, due, actor);
    }

    public UUID plan(UUID item, LocalDate due, UUID actor) {
        var id =
                db.queryForObject(
                        """
            insert into specialty.compliance_task(created_at,created_by,updated_at,updated_by,item_id,due_date,status,
            send_status,owner_org_id,specialty_code,domain_code)
            select ?,?,?,?,id,?,'PLANNED',case when item_type='METER_VERIFY' and definition#>>'{meter,method}'<>'PRE_USE'
                then 'DRAFT' end,owner_org_id,specialty_code,domain_code
            from specialty.compliance_item where id=? and enabled returning id
            """,
                        UUID.class,
                        store.now(),
                        actor,
                        store.now(),
                        actor,
                        due,
                        item);
        if (!due.isAfter(store.today())) enqueue(id);
        return id;
    }

    private void enqueue(UUID id) {
        db.query(
                """
            select i.*,t.backlog_id from specialty.compliance_task t join specialty.compliance_item i on i.id=t.item_id
            where t.id=? and i.enabled and t.status not in ('DONE','CANCELLED') for update of t
            """,
                r -> {
                    var def = json.readValue(r.getString("definition"), Definition.class);
                    var stop = def.shutdown();
                    if (needsPool(stop != null, r.getObject("backlog_id", UUID.class))) {
                        var work =
                                new PmModel.Work(
                                        r.getString("equipment_code") + " · " + def.subType(),
                                        "ITEM",
                                        stop.stop(),
                                        stop.hours(),
                                        stop.cost(),
                                        List.of(),
                                        List.of());
                        var backlog =
                                pool.due(
                                        id,
                                        r.getObject("owner_org_id", UUID.class),
                                        r.getString("specialty_code"),
                                        r.getString("domain_code"),
                                        r.getObject("unit_id", UUID.class),
                                        r.getObject("created_by", UUID.class),
                                        new PmModel.Backlog(
                                                r.getObject("equipment_id", UUID.class),
                                                work,
                                                stop.priority()));
                        db.update(
                                "update specialty.compliance_task set backlog_id=?,version=version+1,updated_at=? where id=?",
                                backlog,
                                store.now(),
                                id);
                    }
                },
                id);
    }

    public void onDue(List<DueItem> items) {
        for (var due : items) {
            var id =
                    db.queryForObject(
                            """
                select t.id from specialty.compliance_task t join specialty.compliance_item i on i.id=t.item_id
                where i.enabled and i.id=? and i.rule_id=? and i.equipment_id=? and t.due_date=? and t.status not in ('DONE','CANCELLED')
                for update of t
                """,
                            UUID.class,
                            due.ownerId(),
                            due.ruleId(),
                            due.objectId(),
                            due.dueDate());
            if (db.update(
                            "update specialty.compliance_task set due_id=? where id=? and due_id is null",
                            due.id(),
                            id)
                    == 1) {
                scheduler.getObject().markGenerated(due.id(), TYPE, id);
                enqueue(id);
            }
        }
    }

    public void advance(
            ComplianceTask t,
            LocalDate done,
            LocalDate next,
            UUID actor,
            boolean updateRegistration) {
        var due =
                db.queryForObject(
                        "select due_id from specialty.compliance_task where id=?",
                        UUID.class,
                        t.id());
        var rule =
                db.queryForObject(
                        "select rule_id from specialty.compliance_item where id=?",
                        UUID.class,
                        t.item());
        if (due != null)
            scheduler.getObject().markDone(due, done.atStartOfDay(ZONE).toOffsetDateTime(), null);
        if (rule != null) {
            if (next == null) scheduler.getObject().pause(rule, "无后续有效检期");
            else scheduler.getObject().setNextDue(rule, next, "检验结果与固定周期");
        }
        db.update(
                """
            update specialty.compliance_item set next_due=?,updated_at=?,updated_by=?,version=version+1,
            registration_version=case when ? then registration_version+1 else registration_version end where id=?
            """,
                next,
                store.now(),
                actor,
                updateRegistration,
                t.item());
        if (next != null) plan(t.item(), next, actor);
    }

    @EventListener
    public void changed(EquipmentUseStatusChanged event) {
        if (active(event.newStatus()) || !identity.confirm(event)) return;
        db.query(
                """
            update specialty.compliance_item set enabled=false,updated_at=?,version=version+1
            where equipment_id=? and enabled returning id,rule_id
            """,
                r -> {
                    var rule = r.getObject(2, UUID.class);
                    if (rule != null) scheduler.getObject().pause(rule, "实物停用");
                    db.update(
                            """
                update specialty.compliance_task set status='CANCELLED',version=version+1,updated_at=?
                where item_id=? and status not in ('DONE','CANCELLED')
                """,
                            store.now(),
                            r.getObject(1, UUID.class));
                    store.audit(r.getObject(1, UUID.class), "withdrawn", null);
                },
                store.now(),
                event.equipmentId());
    }

    public boolean blocked(UUID equipment) {
        return flags.enabled("specialty.se-overdue-ban")
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                """
            select exists(select 1 from specialty.compliance_item i where i.equipment_id=? and i.enabled
            and i.item_type='SE_INSPECTION' and i.definition->>'banApplicable'='true' and i.next_due<?)
            """,
                                Boolean.class,
                                equipment,
                                store.today()));
    }

    public List<UUID> pending() {
        return db.queryForList(
                "select id from specialty.compliance_task where status not in ('DONE','CANCELLED')",
                UUID.class);
    }

    public void scan(UUID id) {
        var today = store.today();
        db.query(
                """
            select t.due_date,i.definition from specialty.compliance_task t join specialty.compliance_item i on i.id=t.item_id
            where t.id=? and t.status not in ('DONE','CANCELLED') and i.enabled for update of t
            """,
                r -> {
                    var due = r.getObject(1, LocalDate.class);
                    if (!today.isBefore(due)) enqueue(id);
                    var d = json.readValue(r.getString(2), Definition.class);
                    if (today.isBefore(due) && !remind(today, due, d.remindDays())) return;
                    String event =
                            today.isAfter(due)
                                    ? "specialty.compliance.overdue"
                                    : "specialty.compliance.due";
                    if (db.update(
                                    "insert into specialty.reminder values(?,?,?) on conflict do nothing",
                                    id,
                                    today,
                                    event)
                            == 1)
                        notices.publishEvent(
                                new NotifyEventCommand(ids.newId(), event, Map.of(), TYPE, id));
                },
                id);
    }
}
