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
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "按当前办理人、单据属地和专业复核范围，后台动作只用锁定的原件")
public class MaterialDesk implements MaterialPassApi {
    private final JdbcTemplate db;
    private final ContractorAccess access;
    private final GateAccess guard;
    private final GateReviewDesk review;
    private final NumberingApi numbers;
    private final MaterialLedger ledger;
    private final QualificationLedger companies;
    private final ObjectMapper json;
    private final FileContentApi binary;
    private final org.springframework.context.ApplicationEventPublisher events;

    public MaterialDesk(
            JdbcTemplate db,
            ContractorAccess access,
            GateAccess guard,
            GateReviewDesk review,
            NumberingApi numbers,
            MaterialLedger ledger,
            QualificationLedger companies,
            ObjectMapper json,
            FileContentApi binary,
            org.springframework.context.ApplicationEventPublisher events) {
        this.db = db;
        this.access = access;
        this.guard = guard;
        this.review = review;
        this.numbers = numbers;
        this.ledger = ledger;
        this.companies = companies;
        this.json = json;
        this.binary = binary;
        this.events = events;
    }

    static final String TYPE = GateAccess.MATERIAL;

    private UUID create(
            UUID id,
            UUID actor,
            UUID owner,
            String specialty,
            UUID company,
            String name,
            String kind,
            String reason,
            UUID entry,
            LocalDate expectedBack,
            BigDecimal value,
            List<GateItem> lines) {
        var external = kind.equals("GOODS");
        boolean back = Set.of("LOAN", "OUTSOURCE_REPAIR").contains(kind);
        valid(back == (expectedBack != null) && (!back || !expectedBack.isBefore(access.day())));
        db.update(
                """
            insert into contractor.material_pass(id,doc_no,owner_org_id,specialty_code,company_id,company_name,
                nature,sub_kind,reason,status,needs_return,expected_back,total_value,entry_id,created_by)
            values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """,
                id,
                numbers.next(TYPE, Map.of()),
                owner,
                specialty,
                company,
                name,
                external ? "EXTERNAL" : "PLANT_OUT",
                kind,
                reason,
                external ? "REGISTERED" : "DRAFT",
                back,
                expectedBack,
                value,
                entry,
                actor);
        for (var item : lines) {
            valid(
                    item.serial() == null
                            || !item.serial().isBlank()
                                    && item.quantity().compareTo(BigDecimal.ONE) == 0);
            db.update(
                    """
                insert into contractor.material_line(pass_id,name,unit,serial_no,qty_planned,created_by) values(?,?,?,?,?,?)
                """,
                    id,
                    item.name(),
                    item.unit(),
                    item.serial(),
                    item.quantity(),
                    actor);
        }
        return id;
    }

    public GateReceipt register(MaterialInput form) {
        var actor = access.require("material:apply");
        access.require("material:view");
        var previous = guard.start(form.operationId(), "material", form);
        if (previous != null) {
            guard.read(TYPE, previous.id(), false, true);
            return previous;
        }
        access.company(form.companyId(), true);
        var company =
                db.queryForMap("select * from contractor.company where id=?", form.companyId());
        var owner = (UUID) company.get("owner_org_id");
        var specialty = (String) company.get("specialty_code");
        if (!guard.host(owner)
                || !guard.allows(TYPE, null, owner, specialty, true)
                || !companies.usable(form.companyId(), true)) throw absent();
        if (form.entryId() != null) {
            access.require("entry:view");
            var row = guard.read(GateAccess.ENTRY, form.entryId(), true, false);
            if (!form.companyId().equals(row.get("company_id"))
                    || !"GOODS".equals(form.kind())
                    || !"ACTIVE".equals(row.get("status"))
                    || access.day().isAfter(GateAccess.date(row, "valid_to"))) throw conflict();
        }
        UUID id =
                create(
                        form.operationId(),
                        actor,
                        owner,
                        specialty,
                        form.companyId(),
                        (String) company.get("name"),
                        form.kind(),
                        form.reason(),
                        form.entryId(),
                        form.expectedBack(),
                        form.totalValue(),
                        form.lines());
        var row = guard.read(TYPE, id, false, true);
        return guard.finish(form.operationId(), id, (String) row.get("status"), "material.created");
    }

    public UUID createForOutsourceRepair(Repair r) {
        if (!access.actor().equals(r.actor())
                || !guard.allows(TYPE, null, r.ownerOrgId(), r.specialty(), true)
                || !access.has("material:apply")
                || !access.has("material:view")
                || !access.allowed(r.companyId(), false)) throw absent();
        if (r.installationId() == null
                || r.photoId() == null
                || r.equipmentCode() == null
                || !companies.usable(r.companyId(), true)) throw conflict();
        var id = db.queryForObject("select uuidv7()", UUID.class);
        create(
                id,
                r.actor(),
                r.ownerOrgId(),
                r.specialty(),
                r.companyId(),
                r.company(),
                "OUTSOURCE_REPAIR",
                r.reason(),
                null,
                r.expectedBack(),
                null,
                List.of(new GateItem("外修设备及附件", "套", BigDecimal.ONE, r.equipmentCode())));
        db.update(
                """
            update contractor.material_pass set wo_id=?,wo_no=?,equipment_id=?,installation_id=?,action_id=?,photo_id=?,accessories=?
            where id=?
            """,
                r.workOrderId(),
                r.number(),
                r.equipmentId(),
                r.installationId(),
                r.actionId(),
                r.photoId(),
                r.accessories(),
                id);
        guard.read(TYPE, id, false, true);
        access.log("material.repair", id);
        return id;
    }

    private boolean overdue(Map<String, Object> row) {
        var date = GateAccess.date(row, "expected_back");
        return "OUT".equals(row.get("status"))
                && date != null
                && date.isBefore(access.day())
                && ledger.lines((UUID) row.get("id")).stream()
                        .anyMatch(l -> l.outbound().compareTo(l.returned()) > 0);
    }

    public Release get(UUID id) {
        access.require("material:view");
        var row = guard.read(TYPE, id, false, false);
        return new Release(
                id, (String) row.get("doc_no"), (String) row.get("status"), overdue(row));
    }

    public boolean stopped(UUID id, String status) {
        return Set.of("CANCELLED", "REJECTED").contains(status)
                && db.queryForObject(
                        "select exists(select 1 from contractor.material_pass where id=? and status=? and wo_id is not null)",
                        Boolean.class,
                        id,
                        status);
    }

    public Crossing original(UUID moveId) {
        return db
                .query(
                        """
            select m.pass_id,m.id,p.wo_id,p.action_id,p.equipment_id,p.installation_id,p.company_id,m.direction,
                m.moved_at,l.serial_no,m.created_by from contractor.material_move m
            join contractor.material_pass p on p.id=m.pass_id join contractor.material_line l on l.pass_id=p.id
            where m.id=? and m.direction in ('OUT','RETURN') and p.sub_kind='OUTSOURCE_REPAIR'
              and m.lines->0->>'lineId'=l.id::text and m.lines->0->>'serial'=l.serial_no and (m.lines->0->>'quantity')::numeric=1
            """,
                        (r, n) ->
                                new Crossing(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        r.getObject(3, UUID.class),
                                        r.getObject(4, UUID.class),
                                        r.getObject(5, UUID.class),
                                        r.getObject(6, UUID.class),
                                        r.getObject(7, UUID.class),
                                        r.getString(8),
                                        r.getObject(9, OffsetDateTime.class),
                                        r.getString(10),
                                        r.getObject(11, UUID.class)),
                        moveId)
                .stream()
                .findFirst()
                .orElseThrow(ContractorAccess::absent);
    }

    private List<String> actions(Map<String, Object> row, boolean gate, List<MaterialLine> lines) {
        String status = (String) row.get("status");
        if (gate) {
            var result =
                    MaterialLedger.options(
                            status,
                            "EXTERNAL".equals(row.get("nature")),
                            (boolean) row.get("needs_return"),
                            lines);
            if (result.contains("IN")) {
                if (!companies.usable((UUID) row.get("company_id"), true))
                    return List.of("ANOMALY");
                if (row.get("entry_id") != null) {
                    var entry = guard.row(GateAccess.ENTRY, (UUID) row.get("entry_id"), false);
                    if (!"ACTIVE".equals(entry.get("status"))
                            || access.day().isBefore(GateAccess.date(entry, "valid_from"))
                            || access.day().isAfter(GateAccess.date(entry, "valid_to")))
                        return List.of("ANOMALY");
                }
            }
            return result;
        }
        if (access.has("material:apply")
                && guard.visible(TYPE, row, true)
                && guard.host((UUID) row.get("owner_org_id"))) {
            if ("DRAFT".equals(status)) return List.of("submit", "cancel");
            if ("REGISTERED".equals(status)) return List.of("cancel");
        }
        return List.of();
    }

    public GateReceipt action(UUID id, String action, GateCommand cmd) {
        access.require("material:view");
        var actor = access.require("material:apply");
        var row = guard.read(TYPE, id, true, true);
        guard.hostWrite(TYPE, row);
        var prior = guard.start(cmd.operationId(), action + id, cmd);
        if (prior != null) return prior;
        if (!cmd.version().equals(row.get("version"))
                || !actions(row, false, List.of()).contains(action)) throw conflict();
        String status = "CANCELLED";
        if ("submit".equals(action)) {
            Map<String, Object> facts = new HashMap<>();
            facts.put("material.subKind", row.get("sub_kind"));
            facts.put("material.applicantOrgId", row.get("owner_org_id"));
            if (row.get("total_value") != null)
                facts.put("material.totalValue", row.get("total_value"));
            review.review(TYPE, id, "APPROVAL", "CTR_MATERIAL_FLOW", facts);
            status = "REVIEWING";
        }
        db.update(
                "update contractor.material_pass set status=?,version=version+1,updated_by=?,updated_at=? where id=?",
                status,
                actor,
                access.now(),
                id);
        if (stopped(id, status)) events.publishEvent(new Stopped(id, status));
        return guard.finish(cmd.operationId(), id, status, "material." + action);
    }

    MaterialCard card(Map<String, Object> row, boolean gate) {
        UUID id = (UUID) row.get("id");
        var lines = ledger.lines(id);
        var history =
                db.query(
                        """
            select id,direction,moved_at,created_by,lines::text,anomaly,photo is not null from contractor.material_move
            where pass_id=? order by id
            """,
                        (r, n) ->
                                new Move(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getObject(3, OffsetDateTime.class),
                                        r.getObject(4, UUID.class),
                                        Arrays.asList(json.readValue(r.getString(5), Pick[].class)),
                                        r.getString(6),
                                        r.getBoolean(7)),
                        id);
        return new MaterialCard(
                id,
                (String) row.get("doc_no"),
                "EAM1:MP:" + row.get("token"),
                (String) row.get("company_name"),
                (String) row.get("sub_kind"),
                (String) row.get("reason"),
                (String) row.get("status"),
                (int) row.get("version"),
                (String) row.get("wo_no"),
                (String) row.get("accessories"),
                GateAccess.date(row, "expected_back"),
                overdue(row),
                lines,
                history,
                gate ? List.of() : guard.reviews(id),
                actions(row, gate, lines));
    }

    public List<MaterialCard> materials(UUID id, boolean gate) {
        access.require(gate ? "gate:operate" : "material:view");
        if (id != null) return List.of(card(guard.read(TYPE, id, false, false), gate));
        return db.queryForList("select * from contractor.material_pass order by id desc").stream()
                .filter(r -> guard.visible(TYPE, r, false))
                .filter(
                        r ->
                                !gate
                                        || Set.of("IN_PLANT", "REGISTERED", "OUT", "APPROVED")
                                                .contains(r.get("status")))
                .map(r -> card(r, gate))
                .toList();
    }

    public byte[] photo(UUID id, UUID move) {
        access.require("material:view");
        guard.read(TYPE, id, false, false);
        var data =
                db
                        .queryForList(
                                "select photo from contractor.material_move where id=? and pass_id=? and photo is not null",
                                byte[].class,
                                move,
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        access.log("material.photo", id);
        return binary.decrypt(data);
    }

    GateReceipt move(GateWrite input) {
        var token = GateAccess.token(input.code(), "EAM1:MP:");
        var id =
                db
                        .queryForList(
                                "select id from contractor.material_pass where token=?",
                                UUID.class,
                                token)
                        .stream()
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        var row = guard.read(TYPE, id, true, false);
        var previous = guard.start(input.operationId(), "move", input);
        if (previous != null) return previous;
        if (!input.version().equals(row.get("version"))
                || !actions(row, true, ledger.lines(id)).contains(input.direction()))
            throw conflict();
        if (input.occurredAt()
                .toInstant()
                .isBefore(((java.sql.Timestamp) row.get("created_at")).toInstant()))
            throw conflict();
        if ("PLANT_OUT".equals(row.get("nature")) && "OUT".equals(input.direction())) {
            if (!db.queryForObject(
                    """
                select exists(select 1 from contractor.entry_review where doc_id=? and doc_type='MATERIAL_PASS'
                    and stage='APPROVAL' and result='APPROVED' and completion_id is not null and updated_at<=?)
                """,
                    Boolean.class,
                    id,
                    input.occurredAt())) throw conflict();
            if ("OUTSOURCE_REPAIR".equals(row.get("sub_kind"))
                    && !companies.usable((UUID) row.get("company_id"), true)) throw conflict();
        }
        var anomaly = "ANOMALY".equals(input.direction());
        if (anomaly)
            valid(
                    input.photo() != null
                            && input.anomaly() != null
                            && !input.anomaly().isBlank()
                            && input.lines().isEmpty());
        else valid(input.photo() == null && input.anomaly() == null);
        if (db.queryForObject(
                "select exists(select 1 from contractor.material_move where pass_id=? and moved_at>?)",
                Boolean.class,
                id,
                input.occurredAt())) throw conflict();
        var result = anomaly ? "ANOMALY" : ledger.apply(id, input.direction(), input.lines());
        db.update(
                "update contractor.material_pass set updated_by=?,updated_at=? where id=?",
                access.actor(),
                access.now(),
                id);
        for (var pick : input.lines())
            db.update(
                    "update contractor.material_line set updated_by=? where id=? and pass_id=?",
                    access.actor(),
                    pick.lineId(),
                    id);
        var move =
                db.queryForObject(
                        """
            insert into contractor.material_move(pass_id,operation_id,direction,moved_at,lines,anomaly,photo,device_id,created_by)
            values(?,?,?,?,?::jsonb,?,?,?,?) returning id
            """,
                        UUID.class,
                        id,
                        input.operationId(),
                        input.direction(),
                        input.occurredAt(),
                        json.writeValueAsString(input.lines()),
                        input.anomaly(),
                        anomaly
                                ? binary.encrypt(RegistrationDesk.image(input.photo(), false))
                                : null,
                        input.deviceId(),
                        access.actor());
        if (!anomaly && row.get("wo_id") != null) events.publishEvent(original(move));
        if (anomaly)
            guard.alert(
                    "material.anomaly", TYPE, id, (UUID) row.get("created_by"), "出入核验异常，原数量未变更");
        if (!anomaly && "OUT".equals(input.direction()))
            guard.alert("material.exited", TYPE, id, (UUID) row.get("created_by"), "物资已出厂");
        guard.read(TYPE, id, false, false);
        return guard.finish(
                input.operationId(),
                id,
                result,
                "material." + input.direction().toLowerCase(Locale.ROOT));
    }

    @Scheduled(cron = "0 0 8 * * *", zone = "Asia/Shanghai")
    public void overdue() {
        for (var row :
                db.queryForList(
                        "select * from contractor.material_pass where status='OUT' and expected_back<?",
                        access.day()))
            if (overdue(row))
                guard.alert(
                        "material.overdue",
                        TYPE,
                        (UUID) row.get("id"),
                        (UUID) row.get("created_by"),
                        "已超过预计返厂日期");
    }
}
