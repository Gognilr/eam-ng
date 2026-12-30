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
import com.plant.eam.org.api.*;
import com.plant.eam.print.api.*;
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
public class ComplianceQueries
        implements EquipmentInspectionApi,
                MeterValidityApi,
                RadiationApi,
                com.plant.eam.print.spi.PrintDataProvider {
    private static final int CURRENT_AND_PREVIOUS = 2;

    private final ComplianceStore store;
    private final JdbcTemplate db;
    private final EquipmentApi equipment;
    private final AssetReferenceLockApi assets;
    private final DataScopeChecker access;
    private final InspectionRegisterApi register;
    private final ObjectMapper json;
    private final ObjectProvider<PrintApi> print;

    public ComplianceQueries(
            ComplianceStore store,
            JdbcTemplate db,
            EquipmentApi equipment,
            AssetReferenceLockApi assets,
            DataScopeChecker access,
            InspectionRegisterApi register,
            ObjectMapper json,
            ObjectProvider<PrintApi> print) {
        this.store = store;
        this.db = db;
        this.equipment = equipment;
        this.assets = assets;
        this.access = access;
        this.register = register;
        this.json = json;
        this.print = print;
    }

    public InspectionBasis basis(UUID id) {
        var actor = store.actor();
        if (!store.has(actor.id(), "se:view") || !store.has(actor.id(), "compliance:view"))
            throw denied();
        var e = assets.lockEquipment(id);
        if (!store.allows(
                actor.id(), null, e.ownerOrgId(), e.specialtyCode(), e.domainCode(), false))
            throw missing();
        boolean blocked = register.blocked(id);
        var outstanding = new ArrayList<UUID>();
        var proofs = new ArrayList<UUID>();
        UUID registration = null;
        LocalDate earliest = null;
        boolean incomplete = false;
        var plans =
                db.queryForList(
                        """
            select i.id from specialty.compliance_item i where i.equipment_id=?
            and i.item_type='SE_INSPECTION' order by i.id for share
            """,
                        UUID.class,
                        id);
        for (var item : plans) {
            var ids =
                    db.queryForList(
                            """
                select t.id from specialty.compliance_task t where t.item_id=? order by t.created_at desc,t.id desc limit 2
                """,
                            UUID.class,
                            item);
            if (ids.isEmpty()) {
                incomplete = true;
                continue;
            }
            var current = store.task(ids.getFirst(), false);
            registration = current.registration();
            if (!current.owner().equals(e.ownerOrgId())
                    || !current.classification().equals(e.classId())
                    || !current.domain().equals(e.domainCode())
                    || !current.specialty().equals(e.specialtyCode())) throw missing();
            if (earliest == null || current.due().isBefore(earliest)) earliest = current.due();
            if (!"PLANNED".equals(current.status()) || current.overdue())
                outstanding.add(current.id());
            if (ids.size() < CURRENT_AND_PREVIOUS) {
                incomplete = true;
                continue;
            }
            var last = store.detail(ids.get(1));
            var cert =
                    last.versions().stream()
                            .filter(
                                    v ->
                                            "complete".equals(v.action())
                                                    && "PASS".equals(v.data().conclusion())
                                                    && v.data().fileId() != null)
                            .findFirst();
            if (!"DONE".equals(last.task().status())
                    || cert.isEmpty()
                    || last.task().completed() == null
                    || last.task().completed().isAfter(store.today())) incomplete = true;
            else proofs.add(cert.get().id());
        }
        String state =
                !active(e.useStatus())
                        ? "INACTIVE"
                        : plans.isEmpty()
                                ? "NO_RECORD"
                                : !outstanding.isEmpty()
                                        ? "REVIEW_REQUIRED"
                                        : incomplete ? "MISSING_EVIDENCE" : "RECORDED";
        return new InspectionBasis(
                id,
                registration,
                state,
                earliest,
                blocked,
                List.copyOf(outstanding),
                List.copyOf(proofs));
    }

    public MeterValidity check(UUID meterId, LocalDate onDate) {
        var actor = store.actor();
        if (!store.has(actor.id(), "meter:view") || !store.has(actor.id(), "compliance:view"))
            throw denied();
        require(meterId != null && onDate != null);
        var id =
                db
                        .query(
                                """
            select t.id from specialty.compliance_item i join specialty.compliance_task t on t.item_id=i.id
            where i.item_type='METER_VERIFY' and i.id=? order by t.created_at desc,t.id desc limit 1
            """,
                                (r, n) -> r.getObject(1, UUID.class),
                                meterId)
                        .stream()
                        .findFirst()
                        .orElseThrow(ComplianceStore::missing);
        var item = store.task(id, false);
        var machine = assets.lockEquipment(item.equipment());
        if (!item.classification().equals(machine.classId())
                || !item.owner().equals(machine.ownerOrgId())
                || !item.domain().equals(machine.domainCode())
                || !item.specialty().equals(machine.specialtyCode())) throw missing();
        boolean live =
                active(machine.useStatus())
                        && item.owner().equals(machine.ownerOrgId())
                        && item.domain().equals(machine.domainCode())
                        && item.specialty().equals(machine.specialtyCode())
                        && !register.blocked(machine.id())
                        && !"CANCELLED".equals(item.status())
                        && "VERIFICATION".equals(item.definition().meter().method());
        var pending = "SENT".equals(item.sendStatus());
        return db
                .query(
                        """
            select v.id,v.conclusion,v.inspected_on,v.valid_until,v.label_code,v.report_no,v.file_id
            from specialty.result_version v join specialty.compliance_task t on v.task_id=t.id
            where t.item_id=? and v.action='return' order by v.created_at desc,v.id desc limit 1
            """,
                        (r, n) -> {
                            var from = r.getObject(3, LocalDate.class);
                            var until = r.getObject(4, LocalDate.class);
                            var label = r.getString(5);
                            boolean ok =
                                    valid(
                                            live && !pending && r.getObject(7) != null,
                                            r.getString(2),
                                            label,
                                            from,
                                            until,
                                            onDate);
                            String reason =
                                    ok
                                            ? "检定有效"
                                            : pending
                                                    ? "送检中"
                                                    : !live
                                                            ? "设备状态或检定方式不适用"
                                                            : until == null
                                                                    ? "缺少有效期"
                                                                    : onDate.isAfter(until)
                                                                            ? "已过期"
                                                                            : "证书日期或标识不适用";
                            return new MeterValidity(
                                    meterId,
                                    ok,
                                    reason,
                                    from,
                                    until,
                                    label,
                                    r.getObject(1, UUID.class),
                                    r.getString(6));
                        },
                        meterId)
                .stream()
                .findFirst()
                .orElseGet(
                        () ->
                                new MeterValidity(
                                        meterId,
                                        false,
                                        pending ? "送检中" : "无检定原件",
                                        null,
                                        null,
                                        null,
                                        null,
                                        null));
    }

    public RadSourceRef record(SourceLocation c) {
        var actor = store.web("rad:edit");
        var prior = store.replay(c.operation(), "location", c);
        var e = assets.lockEquipment(c.equipment());
        store.writable(actor.id(), e);
        require(e.locationId() != null && active(e.useStatus()));
        access.requireRead("ASSET_LOCATION", e.locationId());
        if (prior == null) {
            prior =
                    db.queryForObject(
                            """
                insert into specialty.rad_source(created_at,created_by,updated_at,updated_by,equipment_id,location_id,source_no,description)
                values(?,?,?,?,?,?,?,?) on conflict(equipment_id) do update set location_id=excluded.location_id,
                updated_at=excluded.updated_at,updated_by=excluded.updated_by,description=excluded.description,
                version=specialty.rad_source.version+1 where specialty.rad_source.source_no=excluded.source_no returning id
                """,
                            UUID.class,
                            store.now(),
                            actor.id(),
                            store.now(),
                            actor.id(),
                            e.id(),
                            e.locationId(),
                            c.sourceNo(),
                            c.description());
            store.save(c.operation(), prior, "location", c);
        }
        var key = prior;
        return nearby(e.locationId()).stream()
                .filter(r -> r.id().equals(key))
                .findFirst()
                .orElseThrow(ComplianceStore::missing);
    }

    public List<RadSourceRef> nearby(UUID locationId) {
        var actor = store.actor();
        if (!store.has(actor.id(), "rad:edit") && !store.has(actor.id(), "compliance:view"))
            throw denied();
        access.requireRead("ASSET_LOCATION", locationId);
        return db
                .query(
                        "select id,equipment_id,source_no,description from specialty.rad_source where location_id=?",
                        (r, n) ->
                                new RadSourceRef(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, UUID.class),
                                        locationId,
                                        r.getString(3),
                                        r.getString(4)),
                        locationId)
                .stream()
                .filter(row -> access.canRead("EQUIPMENT", row.equipment()))
                .filter(
                        row -> {
                            var e = equipment.get(row.equipment());
                            return store.allows(
                                            actor.id(),
                                            null,
                                            e.ownerOrgId(),
                                            e.specialtyCode(),
                                            e.domainCode(),
                                            false)
                                    && locationId.equals(e.locationId());
                        })
                .toList();
    }

    public String docType() {
        return "COMPLIANCE";
    }

    public tools.jackson.databind.JsonNode model(UUID docId) {
        store.web("se:view");
        var task = store.task(docId, false);
        if (task.registration() == null) throw missing();
        var rows =
                store.list(null, null, false).stream()
                        .filter(t -> task.registration().equals(t.registration()))
                        .toList();
        return json.valueToTree(
                Map.of(
                        "registration",
                        task.registerCode(),
                        "equipment",
                        task.code(),
                        "name",
                        task.name(),
                        "tasks",
                        rows,
                        "status",
                        task.status(),
                        "due",
                        task.due().toString()));
    }

    public List<PrintModelView> ledger() {
        store.web("se:view");
        var ids = new LinkedHashMap<UUID, UUID>();
        for (var row : store.list(null, null, false))
            if (row.registration() != null) ids.put(row.registration(), row.id());
        return ledgerIds(new ArrayList<>(ids.keySet())).stream()
                .map(k -> print.getObject().model("SE_LEDGER_EXPORT", ids.get(k)))
                .toList();
    }
}
