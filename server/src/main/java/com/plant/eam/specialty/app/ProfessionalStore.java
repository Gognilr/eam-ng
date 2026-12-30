package com.plant.eam.specialty.app;

import static com.plant.eam.specialty.app.ComplianceStore.*;
import static com.plant.eam.specialty.domain.ProfessionalRules.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.specialty.api.*;
import com.plant.eam.specialty.api.ProfessionalModel.*;
import com.plant.eam.specialty.spi.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

@Service
@Transactional
@NoDataScope(reason = "按当前任职和动作权限逐件核对原件范围，系统回执仅按绑定来源和持久化版本办理")
public class ProfessionalStore
        implements ProfessionalEvidenceApi, com.plant.eam.file.spi.BusinessFileOwnerProvider {
    private final ComplianceStore store;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final PermissionApi rights;
    private final DataScopeChecker scope;
    private final UserScopeApi scopes;
    private final AssetReferenceLockApi assets;
    private final EquipmentOccurrenceApi occurrences;
    private final AuditApi audit;
    private final Ids ids;
    private final NotifyApi notices;

    public ProfessionalStore(
            ComplianceStore store,
            JdbcTemplate db,
            ObjectMapper json,
            PermissionApi rights,
            DataScopeChecker scope,
            UserScopeApi scopes,
            AssetReferenceLockApi assets,
            EquipmentOccurrenceApi occurrences,
            AuditApi audit,
            Ids ids,
            NotifyApi notices) {
        this.store = store;
        this.db = db;
        this.json = json;
        this.rights = rights;
        this.scope = scope;
        this.scopes = scopes;
        this.assets = assets;
        this.occurrences = occurrences;
        this.audit = audit;
        this.ids = ids;
        this.notices = notices;
    }

    public static final String DOC = "PROFESSIONAL";
    public static final List<String> KINDS =
            List.of(
                    "ELEC",
                    "LIGHTNING",
                    "UPS",
                    "RELAY",
                    "INTERLOCK",
                    "TML",
                    "LDAR",
                    "RAD",
                    "WELD",
                    "NDT");

    public String docType() {
        return DOC;
    }

    public SpecPlan copy(SpecPlan p) {
        return json.readValue(json.writeValueAsString(p), SpecPlan.class);
    }

    public boolean has(String right) {
        return rights.has(store.actor().id(), right);
    }

    public static String right(String kind, boolean register) {
        return switch (kind) {
            case "ELEC" -> register ? "elec:config" : "elec:edit";
            case "LIGHTNING", "UPS" -> "elec:edit";
            case "RELAY" -> "elec:relay";
            case "INTERLOCK" -> register ? "interlock:edit" : "interlock:test";
            case "TML" -> register ? "tml:edit" : "tml:record";
            case "LDAR" -> register ? "ldar:edit" : "ldar:record";
            case "RAD" -> "rad:edit";
            case "WELD" -> "weld:edit";
            case "NDT" -> register ? "ndt:request" : "ndt:record";
            default -> throw missing();
        };
    }

    public boolean may(String kind, boolean register) {
        var who = store.actor().id();
        return store.has(who, right(kind, register))
                && (!"INTERLOCK".equals(kind) || store.has(who, "interlock:view"));
    }

    public boolean visible(SpecFile f) {
        var who = store.actor().id();
        if (!store.has(who, "compliance:view")
                || !rights.has(who, "asset:equipment:view")
                || !rights.has(who, "asset:location:view")
                || !scope.canRead("EQUIPMENT", f.plan.equipment)
                || !scope.canRead("ASSET_LOCATION", f.location)
                || !scope.canRead(DOC, f.id)) return false;
        var k = f.plan.kind;
        if ("RAD".equals(k) && !may(k, false)
                || "INTERLOCK".equals(k) && !store.has(who, "interlock:view")
                || "RELAY".equals(k) && !may(k, false)) return false;
        if (Set.of("NDT", "WELD").contains(k)
                && !may(k, true)
                && !may("NDT", true)
                && !may("NDT", false)) return false;
        if (f.welder != null && !scope.canRead("ORG_PERSON", f.welder)) return false;
        if (f.source != null
                && (!scope.canRead(f.sourceType, f.source)
                        || "PROJECT".equals(f.sourceType) && !has("project:project:view")
                        || "WO".equals(f.sourceType) && !has("maint:wo:view"))) return false;
        if (f.moc != null && (!scope.canRead("MOC", f.moc) || !has("moc:moc:view"))) return false;
        if (f.backlog != null
                && (!scope.canRead("PM_BACKLOG", f.backlog) || !has("pm:backlog:view")))
            return false;
        return f.order == null || scope.canRead("WO", f.order) && has("maint:wo:view");
    }

    public SpecFile readable(SpecFile f) {
        if (!visible(f)) throw missing();
        return f;
    }

    public SpecFile raw(UUID id, boolean lock) {
        return db
                .query(
                        lock
                                ? "select payload from specialty.professional where id=? for update"
                                : "select payload from specialty.professional where id=? for share",
                        (r, n) -> json.readValue(r.getString(1), SpecFile.class),
                        id)
                .stream()
                .findFirst()
                .orElseThrow(ComplianceStore::missing);
    }

    public boolean writable(SpecFile f) {
        var actor = store.actor().id();
        var doc = new DocumentScope(Set.of(f.owner), f.specialty, f.domain, true, true, true);
        return scopes.scopeOf(actor, DOC, true).includesDocument(f.id, doc, true)
                && scopes.scopeOf(actor, "EQUIPMENT", true)
                        .includesDocument(f.plan.equipment, doc, true);
    }

    public EquipmentRef lock(SpecFile f, OffsetDateTime when) {
        var e = assets.lockEquipment(f.plan.equipment);
        scope.requireWrite("EQUIPMENT", e.id());
        scope.requireRead("ASSET_LOCATION", f.location);
        if (!f.owner.equals(e.ownerOrgId())
                || !f.plan.classification.equals(e.classId())
                || !f.specialty.equals(e.specialtyCode())
                || !f.domain.equals(e.domainCode())
                || !Objects.equals(f.unit, e.unitId())
                || !f.location.equals(e.locationId())) throw missing();
        expect(com.plant.eam.specialty.domain.ComplianceRules.active(e.useStatus()));
        var installed = occurrences.require(e.id(), f.location, store.now());
        samePlace(f.location, e.locationId(), f.installation, installed.installationId());
        if (when != null) {
            require(!when.isAfter(store.now()));
            var original = occurrences.require(e.id(), f.location, when);
            samePlace(f.location, original.locationId(), f.installation, original.installationId());
        }
        return e;
    }

    public SpecFile get(UUID id, boolean write) {
        scope.requireRead(DOC, id);
        if (write) scope.requireWrite(DOC, id);
        var f = readable(raw(id, write));
        if (write && !writable(f)) throw missing();
        return f;
    }

    public List<SpecFile> list() {
        var who = store.actor().id();
        var grant = scopes.scopeOf(who, DOC, false);
        return db
                .query(
                        """
            select p.payload from specialty.professional p where exists (
              select 1 from jsonb_to_recordset(?::jsonb)
                as g(all_organizations boolean,org_ids jsonb,all_specialties boolean,specialty_codes jsonb,all_domains boolean,domain_codes jsonb)
              where (g.all_organizations or jsonb_exists(g.org_ids,cast(p.owner_org_id as text)))
                and (g.all_specialties or jsonb_exists(g.specialty_codes,p.specialty_code))
                and (g.all_domains or jsonb_exists(g.domain_codes,p.domain_code)))
            order by p.due_date,p.code,p.id
            """,
                        (r, n) -> json.readValue(r.getString(1), SpecFile.class),
                        grant.scopeGrantsJson())
                .stream()
                .filter(this::visible)
                .toList();
    }

    public List<SpecEntry> entries(UUID id, Integer version) {
        return db
                .query(
                        """
            select * from specialty.professional_entry where doc_id=? and (?::integer is null or version=?)
            order by version desc
            """,
                        (r, n) ->
                                new SpecEntry(
                                        r.getObject("id", UUID.class),
                                        r.getInt("version"),
                                        r.getString("action"),
                                        r.getObject("created_by", UUID.class),
                                        r.getObject("created_at", OffsetDateTime.class),
                                        json.readValue(r.getString("input"), SpecInput.class),
                                        json.readValue(r.getString("snapshot"), SpecFile.class)),
                        id,
                        version,
                        version)
                .stream()
                .filter(e -> visible(e.snapshot()))
                .filter(
                        e ->
                                e.input().person == null
                                        || scope.canRead("ORG_PERSON", e.input().person))
                .toList();
    }

    public Conclusion original(UUID equipment, UUID id, int version) {
        var f = get(id, false);
        if (!f.plan.equipment.equals(equipment)) throw missing();
        var e = entries(id, version).stream().findFirst().orElseThrow(ComplianceStore::missing);
        var v = e.snapshot();
        return new Conclusion(
                id,
                version,
                e.id(),
                equipment,
                v.installation,
                v.plan.kind,
                v.plan.code,
                v.status,
                v.result,
                v.observed,
                v.attachment,
                v.report,
                v.order,
                v.moc,
                v.mocVersion,
                v.round,
                v.repairs,
                f.version == version && currentInstallation(f));
    }

    private boolean currentInstallation(SpecFile f) {
        var e = assets.lockEquipment(f.plan.equipment);
        return f.location.equals(e.locationId())
                && f.owner.equals(e.ownerOrgId())
                && f.specialty.equals(e.specialtyCode())
                && f.domain.equals(e.domainCode())
                && f.plan.classification.equals(e.classId())
                && com.plant.eam.specialty.domain.ComplianceRules.active(e.useStatus())
                && occurrences
                        .find(e.id(), f.location, store.now())
                        .filter(match -> f.installation.equals(match.installationId()))
                        .isPresent();
    }

    public void persist(SpecFile f, String action, SpecInput c, UUID revision, CurrentUser actor) {
        UUID by = actor == null ? null : actor.id();
        int previous = f.version++;
        var at = store.now();
        var body = json.writeValueAsString(f);
        if (previous < 0) {
            expect(writable(f));
            expect(
                    db.update(
                                    """
                insert into specialty.professional(id,created_at,created_by,updated_at,updated_by,owner_org_id,
                specialty_code,domain_code,location_id,unit_id,equipment_id,installation_id,kind,code,status,due_date,payload)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb) on conflict do nothing
                """,
                                    f.id,
                                    at,
                                    by,
                                    at,
                                    by,
                                    f.owner,
                                    f.specialty,
                                    f.domain,
                                    f.location,
                                    f.unit,
                                    f.plan.equipment,
                                    f.installation,
                                    f.plan.kind,
                                    f.plan.code,
                                    f.status,
                                    f.due,
                                    body)
                            == 1);
        } else
            expect(
                    db.update(
                                    """
            update specialty.professional set updated_at=?,updated_by=?,version=?,status=?,due_date=?,payload=?::jsonb
            where id=? and version=?
            """,
                                    at,
                                    by,
                                    f.version,
                                    f.status,
                                    f.due,
                                    body,
                                    f.id,
                                    previous)
                            == 1);
        if (actor != null) scope.requireWrite(DOC, f.id);
        db.update(
                """
            insert into specialty.professional_entry(id,doc_id,version,created_at,created_by,device_id,action,op_id,input,snapshot)
            values(?,?,?,?,?,?,?,?,?::jsonb,?::jsonb)
            """,
                revision,
                f.id,
                f.version,
                at,
                by,
                actor == null ? null : actor.deviceId(),
                action,
                c.operation,
                json.writeValueAsString(c),
                body);
        expect(
                audit.log(
                                new AuditCommand(
                                        "BUSINESS",
                                        "specialty.record." + action,
                                        "specialty",
                                        DOC,
                                        f.id,
                                        by,
                                        null,
                                        "专业记录办理",
                                        Map.of(
                                                "version",
                                                f.version,
                                                "revision",
                                                revision.toString())))
                        != null);
    }

    public void receipt(UUID op, UUID id, String action, Object request) {
        var actor = store.actor();
        db.update(
                "insert into specialty.receipt values(?,?,?,?,?,?::jsonb,?)",
                op,
                actor.id(),
                actor.deviceId(),
                id,
                action,
                json.writeValueAsString(request),
                store.now());
    }

    public SpecReceipt receipt(UUID id, UUID op) {
        get(id, false);
        var actor = store.actor();
        return db
                .query(
                        """
            select version,snapshot->>'result',snapshot->>'status',created_at from specialty.professional_entry
            where doc_id=? and op_id=? and created_by=? and device_id is not distinct from ?::uuid
            """,
                        (r, n) ->
                                new SpecReceipt(
                                        op,
                                        id,
                                        r.getInt(1),
                                        r.getString(2),
                                        r.getString(3),
                                        r.getObject(4, OffsetDateTime.class)),
                        id,
                        op,
                        actor.id(),
                        actor.deviceId())
                .stream()
                .findFirst()
                .orElseThrow(ComplianceStore::missing);
    }

    public boolean canRead(UUID actor, UUID id) {
        return store.actor().id().equals(actor)
                && scope.canRead(DOC, id)
                && visible(raw(id, false));
    }

    public UUID requireWrite(UUID actor, UUID id) {
        var f = get(id, true);
        if (!store.actor().id().equals(actor)
                || !may(f.plan.kind, false)
                        && !may(f.plan.kind, true)
                        && !("WELD".equals(f.plan.kind) && may("NDT", false))) throw denied();
        return actor;
    }

    public void notify(SpecFile f, String topic) {
        notices.publishEvent(new NotifyEventCommand(ids.newId(), topic, Map.of(), DOC, f.id));
    }

    public Origin source(UUID equipment, UUID id, int version) {
        var f = get(id, false);
        if (!equipment.equals(f.plan.equipment) || version != f.version) throw missing();
        return new Origin(f.sourceType, f.source, f.sourceVersion, f.backlog);
    }

    public com.plant.eam.specialty.api.Compliance.ComplianceTask inspection(UUID id) {
        return store.task(id, false);
    }
}
