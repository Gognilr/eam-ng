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
import com.plant.eam.contractor.domain.GateRules;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class GateStation implements EntryPresenceQuery {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final GateAccess guard;
    private final EntryDesk entries;
    private final MaterialDesk materials;
    private final AccessLedger grants;
    private final FileContentApi binary;
    private final ContractorQualificationApi qualifications;
    private final OrgQueryApi org;
    private final ObjectMapper json;

    public GateStation(
            JdbcTemplate db,
            ContractorAccess access,
            GateAccess guard,
            EntryDesk entries,
            MaterialDesk materials,
            AccessLedger grants,
            FileContentApi binary,
            ContractorQualificationApi qualifications,
            OrgQueryApi org,
            ObjectMapper json) {
        this.db = db;
        this.access = access;
        this.guard = guard;
        this.entries = entries;
        this.materials = materials;
        this.grants = grants;
        this.binary = binary;
        this.qualifications = qualifications;
        this.org = org;
        this.json = json;
    }

    static final String TYPE = GateAccess.ENTRY;
    @org.springframework.beans.factory.annotation.Autowired private QualificationLedger attendance;

    private String face(UUID person) {
        var encrypted =
                db.queryForObject(
                        "select face from contractor.ext_person where id=? and consent_id is not null",
                        byte[].class,
                        person);
        return encrypted == null
                ? null
                : Base64.getEncoder().encodeToString(binary.decrypt(encrypted));
    }

    private boolean inside(UUID person) {
        return db.queryForObject(
                "select exists(select 1 from contractor.presence where person_id=? and inside)",
                Boolean.class,
                person);
    }

    private List<String> options(Map<String, Object> pass, Map<String, Object> row, boolean gate) {
        if (gate) {
            if (!grants.manual()) return List.of();
            if (inside((UUID) pass.get("person_id"))) {
                boolean original =
                        db.queryForObject(
                                "select exists(select 1 from contractor.presence where inside and pass_id=?)",
                                Boolean.class,
                                pass.get("id"));
                return original ? List.of("OUT") : List.of();
            }
            if (grants.validPass(pass, row)) return List.of("IN");
        } else if (access.has("pass:issue") && guard.visible(TYPE, row, true)) {
            if ("VALID".equals(pass.get("status"))) return List.of("suspend", "revoke");
            if ("SUSPENDED".equals(pass.get("status"))) return List.of("revoke");
        }
        return List.of();
    }

    Badge badge(Map<String, Object> pass, Map<String, Object> row, boolean gate) {
        var in = entries.original(row);
        var app = in.input();
        var person = (UUID) pass.get("person_id");
        String status = (String) pass.get("status");
        if (status.equals("VALID") && !grants.validPass(pass, row)) {
            status =
                    access.day().isAfter(GateAccess.date(pass, "valid_to"))
                            ? "EXPIRED"
                            : access.day().isBefore(GateAccess.date(pass, "valid_from"))
                                    ? "FUTURE"
                                    : "RESTRICTED";
        }
        return new Badge(
                (UUID) pass.get("id"),
                person,
                (UUID) row.get("id"),
                (String) row.get("doc_no"),
                "EAM1:PASS:" + pass.get("token"),
                db.queryForObject(
                        "select name from contractor.ext_person where id=?", String.class, person),
                db.queryForObject(
                        "select name from contractor.company where id=?",
                        String.class,
                        app.companyId()),
                app.entryType(),
                GateAccess.date(pass, "valid_from"),
                GateAccess.date(pass, "valid_to"),
                app.escortId() == null ? null : org.person(app.escortId()).name(),
                status,
                gate || access.has("pass:issue") ? face(person) : null,
                in.zones(),
                app.items(),
                (int) pass.get("version"),
                options(pass, row, gate));
    }

    public List<Badge> badges(boolean gate, String code) {
        access.require(gate ? "gate:operate" : "pass:view");
        var list = new ArrayList<Badge>();
        var passes =
                code == null
                        ? db.queryForList("select * from contractor.pass order by id desc")
                        : db.queryForList(
                                "select * from contractor.pass where token=?",
                                GateAccess.token(code, "EAM1:PASS:"));
        for (var p : passes) {
            var row = guard.row(TYPE, (UUID) p.get("entry_id"), false);
            if (guard.visible(TYPE, row, false)
                    && (!gate
                            || code != null
                            || "VALID".equals(p.get("status"))
                            || inside((UUID) p.get("person_id")))) list.add(badge(p, row, gate));
        }
        if (code != null && list.isEmpty()) throw absent();
        return list;
    }

    public byte[] qr(UUID id, boolean material) {
        access.require(material ? "material:view" : "pass:view");
        if (material) {
            var row = guard.read(GateAccess.MATERIAL, id, false, false);
            if (!Set.of("IN_PLANT", "REGISTERED", "OUT", "APPROVED").contains(row.get("status")))
                throw conflict();
            return GateReports.qr("EAM1:MP:" + row.get("token"));
        }
        var pass =
                db.queryForList("select * from contractor.pass where id=?", id).stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var row = guard.read(TYPE, (UUID) pass.get("entry_id"), false, false);
        if (!grants.validPass(pass, row)) throw conflict();
        return GateReports.qr("EAM1:PASS:" + pass.get("token"));
    }

    public GateReceipt invalidate(UUID id, String action, GateCommand cmd) {
        access.require("pass:issue");
        access.require("pass:view");
        UUID entry =
                db
                        .queryForList(
                                "select entry_id from contractor.pass where id=?", UUID.class, id)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var row = guard.read(TYPE, entry, true, true);
        var pass = db.queryForMap("select * from contractor.pass where id=? for update", id);
        var old = guard.start(cmd.operationId(), action + id, cmd);
        if (old != null) return old;
        valid(cmd.reason() != null && !cmd.reason().isBlank());
        if (!cmd.version().equals(pass.get("version"))
                || !options(pass, row, false).contains(action)) throw conflict();
        var status = "suspend".equals(action) ? "SUSPENDED" : "REVOKED";
        grants.invalidate(id, status, cmd.reason());
        return guard.finish(cmd.operationId(), id, status, "pass." + action);
    }

    public GateWindow window(boolean mobile, String code) {
        UUID device = guard.operator(mobile);
        if (code != null) valid(code.startsWith("EAM1:PASS:") || code.startsWith("EAM1:MP:"));
        boolean badges = code == null || code.startsWith("EAM1:PASS:");
        boolean goods = code == null || code.startsWith("EAM1:MP:");
        UUID material =
                goods && code != null
                        ? db
                                .queryForList(
                                        "select id from contractor.material_pass where token=?",
                                        UUID.class,
                                        GateAccess.token(code, "EAM1:MP:"))
                                .stream()
                                .findFirst()
                                .orElseThrow(ContractorAccess::absent)
                        : null;
        var result =
                new GateWindow(
                        access.now(),
                        grants.adapter().mode(),
                        grants.manual(),
                        device,
                        badges ? badges(true, code) : List.of(),
                        goods ? materials.materials(material, true) : List.of());
        guard.operator(mobile);
        access.log("gate.verified", device == null ? access.actor() : device);
        return result;
    }

    public GateReceipt write(boolean mobile, GateWrite input) {
        var device = guard.operator(mobile);
        if (!Objects.equals(device, input.deviceId())) throw absent();
        if (input.occurredAt().isAfter(access.now())) throw conflict();
        if (input.code().startsWith("EAM1:MP:")) return materials.move(input);
        valid(
                input.lines().isEmpty()
                        && input.photo() == null
                        && input.anomaly() == null
                        && input.locationId() != null);
        var token = GateAccess.token(input.code(), "EAM1:PASS:");
        var found =
                db.queryForList("select * from contractor.pass where token=?", token).stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var entry = guard.read(TYPE, (UUID) found.get("entry_id"), true, false);
        var pass = db.queryForMap("select * from contractor.pass where token=? for update", token);
        var prior = guard.start(input.operationId(), "pass", input);
        if (prior != null) return prior;
        var id = (UUID) pass.get("id");
        if ((!"OUT".equals(input.direction()) && !input.version().equals(pass.get("version")))
                || !options(pass, entry, true).contains(input.direction())) throw conflict();
        accept(
                "GATE_SCAN",
                new GateEvent(
                        input.operationId().toString(),
                        id,
                        input.locationId(),
                        input.gatePoint(),
                        input.direction(),
                        input.occurredAt()),
                access.actor());
        guard.operator(mobile);
        guard.read(TYPE, (UUID) entry.get("id"), false, false);
        return guard.finish(input.operationId(), id, input.direction(), "gate.recorded");
    }

    void accept(String source, GateEvent event, UUID actor) {
        valid(
                event != null
                        && event.at() != null
                        && !event.at().isAfter(access.now())
                        && Set.of("IN", "OUT").contains(event.direction()));
        var digest = GateAccess.digest(json.writeValueAsString(event));
        var receipt =
                db.queryForList(
                        """
            insert into contractor.access_receipt(source,event_key,fingerprint,created_by) values(?,?,?,?)
            on conflict(source,event_key) do nothing returning id
            """,
                        UUID.class,
                        source,
                        event.eventKey(),
                        digest,
                        actor);
        if (receipt.isEmpty()) {
            if (!digest.equals(
                    db.queryForObject(
                            "select fingerprint from contractor.access_receipt where source=? and event_key=?",
                            String.class,
                            source,
                            event.eventKey()))) throw conflict();
            return;
        }
        var pass =
                db
                        .queryForList(
                                "select * from contractor.pass where id=? for update",
                                event.passId())
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var entry = guard.row(TYPE, (UUID) pass.get("entry_id"), false);
        if (actor != null && !guard.visible(TYPE, entry, false)) throw absent();
        var person = (UUID) pass.get("person_id");
        var company = (UUID) entry.get("company_id");
        access.lock(company, person);
        var incoming = "IN".equals(event.direction());
        if (entries.original(entry).zones().stream()
                .noneMatch(z -> z.locationId().equals(event.locationId()))) throw absent();
        var at = event.at().atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDate();
        if (event.at()
                .isBefore(
                        ((java.sql.Timestamp) pass.get("created_at"))
                                .toInstant()
                                .atOffset(ZoneOffset.UTC))) throw conflict();
        if ("GATE_SCAN".equals(source)) {
            if (incoming
                    && (!grants.validPass(pass, entry)
                            || !GateRules.current(
                                    "VALID",
                                    GateAccess.date(pass, "valid_from"),
                                    GateAccess.date(pass, "valid_to"),
                                    at))) throw conflict();
            if (!incoming
                    && !db.queryForObject(
                            "select exists(select 1 from contractor.presence where inside and pass_id=?)",
                            Boolean.class,
                            event.passId())) throw conflict();
            if (incoming == inside(person)
                    || db.queryForObject(
                            "select exists(select 1 from contractor.presence where person_id=? and event_at>=?)",
                            Boolean.class,
                            person,
                            event.at())) throw conflict();
        }
        // 闸机原始通行是已发生的事实。异常入场也须清点，不能据此恢复资格。
        db.update(
                """
            insert into contractor.access_event(id,event_at,person_id,pass_id,location_id,direction,gate_point,received_at,recorded_by)
            values(?,?,?,?,?,?,?,?,?)
            """,
                receipt.getFirst(),
                event.at(),
                person,
                event.passId(),
                event.locationId(),
                event.direction(),
                event.point(),
                access.now(),
                actor);
        int applied =
                db.update(
                        """
            insert into contractor.presence(person_id,pass_id,location_id,inside,event_at,receipt_id,created_by)
            values(?,?,?,?,?,?,?) on conflict(person_id) do update set pass_id=excluded.pass_id,location_id=excluded.location_id,
            inside=excluded.inside,event_at=excluded.event_at,receipt_id=excluded.receipt_id,updated_at=current_timestamp,
            version=contractor.presence.version+1 where excluded.event_at>contractor.presence.event_at
            """,
                        person,
                        event.passId(),
                        event.locationId(),
                        incoming,
                        event.at(),
                        receipt.getFirst(),
                        actor);
        if (incoming && applied == 1) {
            if (access.day().equals(at)) qualifications.attendance(company, person, false);
            else attendance.entered(company, person, at);
            if (!grants.validPass(pass, entry))
                guard.alert(
                        "entry.expired-inside",
                        TYPE,
                        (UUID) entry.get("id"),
                        (UUID) entry.get("created_by"),
                        "外部通行与当前准入不符");
        }
    }

    public byte[] export(UUID location, UUID company, UUID entryId, LocalDate day) {
        var data = muster(location, company, entryId, day);
        access.log("presence.export", access.actor());
        return GateReports.muster(data.people());
    }

    public Muster muster(UUID location, UUID company, UUID entryId, LocalDate day) {
        access.require("presence:view");
        var people = new ArrayList<Occupant>();
        var visits = new ArrayList<Visit>();
        var unique = new HashSet<UUID>();
        int count = 0;
        var start = day.atStartOfDay(ZoneId.of("Asia/Shanghai")).toOffsetDateTime();
        for (var row :
                db.queryForList(
                        """
            select e.id,e.owner_org_id,e.specialty_code,e.doc_no,e.company_id,c.name company,p.name,x.location_id,
            z.location_name,x.event_at,x.direction,x.received_at,x.source,p.id person,b.status,b.valid_to,x.present
            from (
                select pass_id,location_id,event_at,null::text direction,null::timestamptz received_at,null::text source,true present
                from contractor.presence where inside
                union all
                select a.pass_id,a.location_id,a.event_at,a.direction,a.received_at,r.source,false
                from contractor.access_event a join contractor.access_receipt r on r.id=a.id where a.event_at>=? and a.event_at<?
            ) x join contractor.pass b on b.id=x.pass_id join contractor.entry_permit e on e.id=b.entry_id
            join contractor.ext_person p on p.id=b.person_id join contractor.company c on c.id=e.company_id
            join contractor.access_group z on z.location_id=x.location_id order by z.location_name,x.event_at
            """,
                        start,
                        start.plusDays(1))) {
            if (!guard.visible(TYPE, row, false)
                    || location != null && !location.equals(row.get("location_id"))
                    || company != null && !company.equals(row.get("company_id"))
                    || entryId != null && !entryId.equals(row.get("id"))) continue;
            var person = (UUID) row.get("person");
            var time =
                    ((java.sql.Timestamp) row.get("event_at"))
                            .toInstant()
                            .atOffset(start.getOffset());
            if ((boolean) row.get("present"))
                people.add(
                        new Occupant(
                                person,
                                (String) row.get("name"),
                                (String) row.get("company"),
                                (UUID) row.get("location_id"),
                                (String) row.get("location_name"),
                                (String) row.get("doc_no"),
                                time,
                                !"VALID".equals(row.get("status"))
                                        || access.day().isAfter(GateAccess.date(row, "valid_to"))));
            else {
                if ("IN".equals(row.get("direction"))) {
                    count++;
                    unique.add(person);
                }
                visits.add(
                        new Visit(
                                (String) row.get("name"),
                                (String) row.get("doc_no"),
                                (String) row.get("location_name"),
                                (String) row.get("direction"),
                                (String) row.get("source"),
                                time,
                                ((java.sql.Timestamp) row.get("received_at"))
                                        .toInstant()
                                        .atOffset(start.getOffset())));
            }
        }
        return new Muster(people, visits, count, unique.size());
    }

    @Override
    public boolean enteredOn(UUID person, LocalDate day) {
        var start = day.atStartOfDay(ZoneId.of("Asia/Shanghai")).toOffsetDateTime();
        return db.queryForObject(
                """
            select exists(select 1 from contractor.access_event where person_id=? and event_at>=? and event_at<? and direction='IN')
            """,
                Boolean.class,
                person,
                start,
                start.plusDays(1));
    }

    @Override
    public boolean isInside(UUID person) {
        return inside(person);
    }

    @Override
    public boolean canWork(UUID person, UUID location, Set<String> certificates) {
        if (!inside(person) || !enteredOn(person, access.day())) return false;
        for (var pass :
                db.queryForList(
                        "select * from contractor.pass where person_id=? and status='VALID'",
                        person)) {
            var row = guard.row(TYPE, (UUID) pass.get("entry_id"), false);
            if (guard.visible(TYPE, row, false)
                    && grants.validPass(pass, row)
                    && entries.requirement(row).canBeWorker()
                    && entries.original(row).input().locations().contains(location)
                    && qualifications
                            .check((UUID) row.get("company_id"), person)
                            .certificates()
                            .containsAll(certificates)) return true;
        }
        return false;
    }
}
