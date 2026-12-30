package com.plant.eam.hazard.app;

import static com.plant.eam.hazard.api.HazardModel.*;
import static com.plant.eam.hazard.app.HazardAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.imports.ImportFingerprint;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.hazard.domain.HazardRules;
import com.plant.eam.hazard.spi.HazardVerifierProvider;
import com.plant.eam.iam.api.UserQueryApi;
import com.plant.eam.inspection.api.AnomalyModel.UrgentReported;
import com.plant.eam.inspection.api.HazardOriginApi;
import com.plant.eam.inspection.api.HazardOriginApi.Origin;
import com.plant.eam.lifecycle.api.DocLinkApi;
import com.plant.eam.lifecycle.api.DocRef;
import com.plant.eam.lifecycle.api.LinkType;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "逐单核对隐患范围、当前目标和本人或核实规则，紧急订阅只接受原始分支")
public class HazardService {
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<GovernanceDesk> governance;

    @org.springframework.beans.factory.annotation.Autowired private HazardViolations violations;
    private final ObjectProvider<DocLinkApi> links;
    private final HazardAccess access;
    private final JdbcTemplate db;
    private final Ids ids;
    private final Clock clock;
    private final NumberingApi numbers;
    private final HazardOriginApi sources;
    private final HazardPhotos photos;
    private final DictionaryApi catalog;
    private final AssetReferenceLockApi locks;
    private final LocationApi locations;
    private final EquipmentApi machines;
    private final AuditApi audit;
    private final NotifyApi notify;
    private final OrgQueryApi org;
    private final UserQueryApi accounts;
    private final RuleEngine rules;
    private final ObjectMapper json;
    private final List<HazardVerifierProvider> providers;

    HazardService(
            HazardAccess access,
            Ids ids,
            Clock clock,
            NumberingApi numbers,
            HazardOriginApi sources,
            HazardPhotos photos,
            DictionaryApi catalog,
            AssetReferenceLockApi locks,
            LocationApi locations,
            EquipmentApi machines,
            AuditApi audit,
            NotifyApi notify,
            OrgQueryApi org,
            UserQueryApi accounts,
            RuleEngine rules,
            ObjectMapper json,
            List<HazardVerifierProvider> providers,
            ObjectProvider<DocLinkApi> links) {
        this.links = links;
        this.access = access;
        db = access.db;
        this.ids = ids;
        this.clock = clock;
        this.numbers = numbers;
        this.sources = sources;
        this.photos = photos;
        this.catalog = catalog;
        this.locks = locks;
        this.locations = locations;
        this.machines = machines;
        this.audit = audit;
        this.notify = notify;
        this.org = org;
        this.accounts = accounts;
        this.rules = rules;
        this.json = json;
        this.providers = List.copyOf(providers);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    List<HazardChoice> options(String type) {
        return catalog.all().stream()
                .filter(t -> type.equals(t.code()))
                .flatMap(t -> t.items().stream())
                .filter(DictionaryItemView::enabled)
                .map(v -> new HazardChoice(v.code(), v.name()))
                .toList();
    }

    private HazardVerifierProvider.Assignment assignment(
            String source, String level, String category, UUID owner) {
        if (providers.size() != 1) return null;
        var selected = providers.getFirst().resolve(source, level, category, owner).orElse(null);
        if (selected == null
                || selected.ruleVersion() == null
                || selected.userIds().isEmpty()
                || !accounts.activeAccountIds(selected.userIds()).equals(selected.userIds()))
            return null;
        return selected;
    }

    boolean assigned(UserPrincipal user, HazardView row) {
        if (!access.has(user, VIEW) || !access.covers(user, row.ownerOrgId(), true)) return false;
        var current =
                assignment(
                        row.source(), row.suggestedLevel(), row.categoryCode(), row.ownerOrgId());
        return current != null
                && current.userIds().contains(user.userId())
                && !db.queryForList(
                                """
                select id from hazard.hazard where id=? and rule_version=? and ?=any(verifier_ids)
                """,
                                UUID.class,
                                row.id(),
                                current.ruleVersion(),
                                user.userId())
                        .isEmpty();
    }

    HazardView get(UserPrincipal user, UUID id) {
        if (!access.visible(user, id)) throw missing();
        var actions = new ArrayList<String>();
        var row =
                db
                        .query(
                                """
                select * from hazard.hazard where id=?
                """,
                                (r, n) ->
                                        new HazardView(
                                                id,
                                                r.getString("doc_no"),
                                                r.getInt("version"),
                                                r.getString("status"),
                                                r.getString("source"),
                                                r.getObject("owner_org_id", UUID.class),
                                                r.getObject("equipment_id", UUID.class),
                                                r.getObject("location_id", UUID.class),
                                                r.getObject("reporter_id", UUID.class),
                                                r.getObject("found_at", OffsetDateTime.class),
                                                r.getObject("created_at", OffsetDateTime.class),
                                                r.getString("description"),
                                                List.of(
                                                        (UUID[])
                                                                r.getArray("photo_ids").getArray()),
                                                r.getObject("anomaly_id", UUID.class),
                                                r.getObject("occurrence_id", UUID.class),
                                                r.getString("category_code"),
                                                r.getString("suggested_level"),
                                                r.getString("level_code"),
                                                r.getObject("resp_org_id", UUID.class),
                                                r.getObject("resp_person_id", UUID.class),
                                                r.getObject("due_at", OffsetDateTime.class),
                                                r.getString("measures"),
                                                r.getObject("temporary", Boolean.class),
                                                r.getString("reason"),
                                                r.getObject("duplicate_of", UUID.class),
                                                actions),
                                id)
                        .stream()
                        .findFirst()
                        .orElseThrow(HazardAccess::missing);
        if ("DRAFT".equals(row.status())
                && access.has(user, REPORT)
                && access.covers(user, row.ownerOrgId(), true)
                && (user.personId().equals(row.reporterId())
                        || row.anomalyId() != null && access.has(user, VIEW))
                && (row.photoIds().isEmpty()
                        || assignment(
                                        row.source(),
                                        row.suggestedLevel(),
                                        row.categoryCode(),
                                        row.ownerOrgId())
                                != null)) actions.add("report");
        if ("PENDING_VERIFY".equals(row.status()) && assigned(user, row))
            actions.addAll(List.of("verify", "reject-not-hazard", "mark-duplicate"));
        if (access.has(user, VIEW)) governance.getObject().actions(user, row);
        if (!access.visible(user, id)) throw missing();
        return row;
    }

    public HazardDesk list(boolean mobile, boolean mine) {
        var user = access.actor(mobile);
        if (!access.has(user, mine ? REPORT : VIEW)) throw denied();
        var rows = new ArrayList<HazardView>();
        for (UUID id :
                db.queryForList(
                        """
                select id from hazard.hazard where not ? or created_by=? order by created_at desc,id
                """,
                        UUID.class,
                        mine,
                        user.userId())) {
            if (access.visible(user, id)) rows.add(get(user, id));
        }
        if (user != access.actor(mobile)) throw denied();
        return new HazardDesk(
                rows,
                options("HAZARD_CATEGORY"),
                options("HAZARD_LEVEL"),
                access.has(user, REPORT) ? List.of("report") : List.of());
    }

    HazardReceipt replay(UUID op, UserPrincipal user, String hash) {
        db.queryForList("select pg_advisory_xact_lock(hashtextextended(cast(? as text),0))", op);
        return db
                .query(
                        """
                select a.hazard_id,h.doc_no,a.stage,a.doc_version,a.created_by,a.device_id,a.binding
                from hazard.intake_action a join hazard.hazard h on h.id=a.hazard_id where op_id=?
                """,
                        (r, n) -> {
                            if (!user.userId().equals(r.getObject(5, UUID.class))
                                    || !Objects.equals(r.getObject(6, UUID.class), user.deviceId())
                                    || !r.getString(7).equals(hash)) throw changed();
                            var id = r.getObject(1, UUID.class);
                            if (!access.visible(user, id)) throw missing();
                            access.write(id);
                            return new HazardReceipt(
                                    id, r.getString(2), r.getString(3), r.getInt(4));
                        },
                        op)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private HazardReceipt save(
            UUID id, UUID op, UserPrincipal user, String action, String hash, boolean urgent) {
        var at = now();
        var receipt =
                db.query(
                                "select doc_no,status,version from hazard.hazard where id=?",
                                (r, n) ->
                                        new HazardReceipt(
                                                id, r.getString(1), r.getString(2), r.getInt(3)),
                                id)
                        .getFirst();
        var priorVersion =
                db.queryForObject(
                        "select max(doc_version) from hazard.intake_action where hazard_id=?",
                        Integer.class,
                        id);
        if (!HazardRules.newer(priorVersion, receipt.version())
                || receipt.version() != (priorVersion == null ? 0 : priorVersion + 1))
            throw changed();
        db.update(
                """
                insert into hazard.intake_action(created_at,created_by,device_id,hazard_id,action,op_id,binding,stage,doc_version)
                values(?,?,?,?,?,?,?,?,?)
                """,
                at,
                user.userId(),
                user.deviceId(),
                id,
                action,
                op,
                hash,
                receipt.status(),
                receipt.version());
        if (audit.log(
                        new AuditCommand(
                                "BUSINESS",
                                "hazard." + action,
                                "hazard",
                                DOC,
                                id,
                                user.userId(),
                                user.getUsername(),
                                "隐患初报与核实",
                                Map.of(
                                        "version",
                                        receipt.version(),
                                        "state",
                                        receipt.status(),
                                        "operation",
                                        op)))
                == null) throw changed();
        var owner =
                db.queryForObject(
                        "select owner_org_id from hazard.hazard where id=?", UUID.class, id);
        var event =
                switch (receipt.status()) {
                    case "PENDING_VERIFY" -> "hazard.hazard.reported";
                    case "PENDING_RECTIFY", "PENDING_MAJOR_CONFIRM" -> "hazard.hazard.verified";
                    case "NOT_HAZARD", "DUPLICATE" -> "hazard.hazard.rejected";
                    default -> null;
                };
        if (event != null)
            notify.publishEvent(
                    new NotifyEventCommand(
                            ids.newId(), event, Map.of("ownerOrgId", owner), DOC, id));
        db.query(
                """
                select source_branch,occurrence_id from hazard.hazard where id=? and source_branch is not null
                """,
                r -> {
                    sources.progress(
                            r.getObject(1, UUID.class),
                            r.getObject(2, UUID.class),
                            id,
                            receipt.no(),
                            receipt.version(),
                            receipt.status(),
                            at);
                },
                id);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        if (readOnly || access.actor(user.deviceId() != null) != user)
                            throw denied();
                        if (!urgent) {
                            if (!access.has(
                                            user,
                                            "report".equals(action) || "draft".equals(action)
                                                    ? REPORT
                                                    : VIEW)
                                    || !access.visible(user, id)) throw missing();
                            access.write(id);
                        }
                    }
                });
        return receipt;
    }

    private record Target(UUID machine, UUID location, UUID owner, String criticality) {}

    private Target target(HazardReport body, Origin origin) {
        if (origin != null) {
            return new Target(
                    origin.equipment(), origin.location(), origin.owner(), origin.criticality());
        }
        if (body.code() == null || body.code().isBlank()) throw bad();
        if (body.location()) {
            var loc = locations.byTag(body.code().strip()).orElseThrow(HazardAccess::missing);
            var locked = locks.lockLocation(loc.id());
            if (!"ACTIVE".equals(locked.status()) || !body.code().strip().equals(locked.tagNo()))
                throw missing();
            return new Target(null, locked.id(), locked.effectiveOwnerOrgId(), null);
        }
        var machine = machines.byCode(body.code().strip()).orElseThrow(HazardAccess::missing);
        var locked = locks.lockEquipment(machine.id());
        if (machine.version() != locked.version()) throw changed();
        return new Target(
                locked.id(), locked.locationId(), locked.ownerOrgId(), locked.criticality());
    }

    private void dictionary(String category, String level) {
        if (category != null) catalog.requireEnabledForReference("HAZARD_CATEGORY", category);
        if (level != null) catalog.requireEnabledForReference("HAZARD_LEVEL", level);
    }

    private HazardReceipt insert(
            UserPrincipal user, HazardReport body, Origin origin, UUID key, String hash) {
        return insert(user, body, origin, key, hash, null);
    }

    HazardReceipt insert(
            UserPrincipal user,
            HazardReport body,
            Origin origin,
            UUID key,
            String hash,
            UUID visit) {
        boolean urgent = origin != null && origin.urgent();
        var target = target(body, origin);
        if (target.owner() == null || !urgent && !access.covers(user, target.owner(), true))
            throw missing();
        var now = now();
        var found = origin == null ? body.foundAt() == null ? now : body.foundAt() : origin.at();
        var text = origin == null ? body.description() : origin.description();
        if (text == null || text.isBlank() || !urgent && found.isAfter(now)) throw bad();
        var attachments = new ArrayList<UUID>();
        if (origin != null) attachments.addAll(origin.photos());
        body.photos().forEach(p -> attachments.add(p.fileId()));
        if (attachments.isEmpty() && origin == null && !body.draft()
                || new HashSet<>(attachments).size() != attachments.size()) throw bad();
        var source =
                visit != null
                        ? "EXTERNAL"
                        : urgent ? "URGENT" : origin != null ? "ANOMALY" : "SNAPSHOT";
        String suggested = body.suggestedLevel();
        UUID ruleId = null;
        if (urgent) {
            var facts = new LinkedHashMap<String, Object>();
            facts.put("anomaly.phenomenonCode", origin.phenomenon());
            facts.put("equipment.criticality", target.criticality());
            var suggestion = rules.suggestion("HAZARD_URGENT_LEVEL", new Facts(facts));
            if (suggestion.isPresent()) {
                var choice =
                        Objects.toString(suggestion.get().outputs().get("suggestedLevel"), null);
                if (choice != null
                        && catalog.item("HAZARD_LEVEL", choice)
                                .filter(DictionaryItemView::enabled)
                                .isPresent()) {
                    suggested = choice;
                    ruleId = suggestion.get().versionId();
                }
            }
        }
        dictionary(body.categoryCode(), suggested);
        var assignment =
                body.draft()
                        ? null
                        : assignment(source, suggested, body.categoryCode(), target.owner());
        String status = HazardRules.stage(!attachments.isEmpty(), assignment != null);
        var id = ids.newId();
        db.update(
                """
                insert into hazard.hazard(id,created_at,created_by,doc_no,status,source,owner_org_id,equipment_id,
                    location_id,reporter_id,found_at,description,photo_ids,category_code,suggested_level,source_branch,
                    anomaly_id,occurrence_id,verifier_ids,rule_version,urgent_rule_version)
                values (?,?,?,?,?,?,?,?,?,?,?,?,cast(? as uuid[]),?,?,?,?,?,cast(? as uuid[]),?,?)
                """,
                id,
                now,
                user.userId(),
                numbers.next(DOC, Map.of()),
                status,
                source,
                target.owner(),
                target.machine(),
                target.location(),
                origin == null ? user.personId() : origin.person(),
                found,
                text,
                attachments.toArray(UUID[]::new),
                body.categoryCode(),
                suggested,
                origin == null ? null : origin.branch(),
                origin == null ? null : origin.anomaly(),
                origin == null ? null : origin.occurrence(),
                assignment == null ? new UUID[0] : assignment.userIds().toArray(UUID[]::new),
                assignment == null ? null : assignment.ruleVersion(),
                ruleId);
        if (visit != null) db.update("update hazard.hazard set ext_id=? where id=?", visit, id);
        if (!urgent) access.write(id);
        photos.bind(user.userId(), user.deviceId() != null, id, body.photos());
        if (origin != null && !urgent) {
            links.getObject()
                    .link(
                            new DocRef("INSP_ANOMALY", origin.anomaly(), null),
                            new DocRef(DOC, id, null),
                            LinkType.SOURCE);
        }
        return save(id, key, user, body.draft() ? "draft" : "report", hash, urgent);
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void urgent(UrgentReported event) {
        if (!db.queryForList(
                        "select id from hazard.hazard where occurrence_id=?",
                        UUID.class,
                        event.occurrenceId())
                .isEmpty()) return;
        var origin = sources.urgent(event);
        if (!db.queryForList(
                        "select id from hazard.hazard where source_branch=?",
                        UUID.class,
                        origin.branch())
                .isEmpty()) return;
        var current = SecurityContextHolder.getContext().getAuthentication();
        var user =
                access.actor(
                        current.getPrincipal() instanceof UserPrincipal p && p.deviceId() != null);
        insert(
                user,
                new HazardReport(null, false, null, null, null, null, null, null, List.of(), false),
                origin,
                origin.branch(),
                ImportFingerprint.of(origin.branch().toString(), origin.occurrence().toString()));
    }

    public HazardReceipt report(boolean mobile, HazardReport body, UUID key) {
        var user = access.actor(mobile);
        if (!access.has(user, REPORT) || mobile && body.draft()) throw denied();
        var hash = ImportFingerprint.of("report", json.writeValueAsString(body));
        var prior = replay(key, user, hash);
        if (prior != null) return prior;
        if ((body.anomalyId() == null) != (body.anomalyVersion() == null)
                || body.anomalyId() != null
                        && (body.draft()
                                || body.foundAt() != null
                                || body.code() != null
                                || body.description() != null
                                || body.location())) throw bad();
        var origin =
                body.anomalyId() == null
                        ? null
                        : sources.transfer(body.anomalyId(), body.anomalyVersion());
        return insert(user, body, origin, key, hash);
    }

    public HazardReceipt decide(
            boolean mobile, UUID id, String action, HazardDecision body, UUID key) {
        var user = access.actor(mobile);
        if (!access.has(user, "report".equals(action) ? REPORT : VIEW)) throw denied();
        var hash = ImportFingerprint.of(action, id.toString(), json.writeValueAsString(body));
        var prior = replay(key, user, hash);
        if (prior != null) return prior;
        db.queryForList("select id from hazard.hazard where id=? for update", UUID.class, id);
        access.write(id);
        var row = get(user, id);
        if (!Set.of("DRAFT", "PENDING_VERIFY").contains(row.status())
                || body.version() != row.version()
                || !row.availableActions().contains(action)) throw changed();
        var now = now();
        if (!"report".equals(action) && !body.photos().isEmpty()) throw bad();
        switch (action) {
            case "report" -> {
                var combined = new ArrayList<>(row.photoIds());
                body.photos().forEach(p -> combined.add(p.fileId()));
                if (combined.isEmpty() || new HashSet<>(combined).size() != combined.size())
                    throw bad();
                var a =
                        assignment(
                                row.source(),
                                row.suggestedLevel(),
                                row.categoryCode(),
                                row.ownerOrgId());
                if (a == null && body.photos().isEmpty()) throw changed();
                photos.bind(user.userId(), mobile, id, body.photos());
                db.update(
                        """
                        update hazard.hazard set photo_ids=cast(? as uuid[]),status=?,verifier_ids=cast(? as uuid[]),
                        rule_version=? where id=?
                        """,
                        combined.toArray(UUID[]::new),
                        HazardRules.stage(true, a != null),
                        a == null ? new UUID[0] : a.userIds().toArray(UUID[]::new),
                        a == null ? null : a.ruleVersion(),
                        id);
            }
            case "reject-not-hazard" ->
                    db.update(
                            "update hazard.hazard set status='NOT_HAZARD',reason=? where id=?",
                            HazardRules.reason(body.reason()),
                            id);
            case "mark-duplicate" -> {
                if (body.duplicateOf() == null || id.equals(body.duplicateOf())) throw bad();
                db.queryForList(
                        "select id from hazard.hazard where id=? for update",
                        UUID.class,
                        body.duplicateOf());
                var target = get(user, body.duplicateOf());
                if (Set.of("NOT_HAZARD", "DUPLICATE", "DRAFT").contains(target.status()))
                    throw changed();
                access.write(target.id());
                db.update(
                        "update hazard.hazard set status='DUPLICATE',duplicate_of=? where id=?",
                        target.id(),
                        id);
            }
            case "verify" -> {
                if (body.levelCode() == null
                        || body.categoryCode() == null
                        || body.measures() == null
                        || body.measures().isBlank()
                        || body.temporary() == null
                        || body.dueAt() == null
                        || !body.dueAt().isAfter(now)
                        || body.respOrgId() == null
                        || body.respPersonId() == null) throw bad();
                dictionary(body.categoryCode(), body.levelCode());
                governance.getObject().verifyPolicy(body);
                violations.confirm(user, id, body);
                if (!access.has(user, "sys:org:view")
                        || !access.has(user, "sys:person:view")
                        || !access.read("ORG_UNIT", body.respOrgId())
                        || !access.read("ORG_PERSON", body.respPersonId())) throw missing();
                var person = org.person(body.respPersonId());
                if (!"ACTIVE".equals(org.unit(body.respOrgId()).status())
                        || !"ACTIVE".equals(person.status())
                        || !body.respOrgId().equals(person.orgUnitId())) throw missing();
                db.update(
                        """
                        update hazard.hazard set status=?,level_code=?,category_code=?,resp_org_id=?,resp_person_id=?,
                        due_at=?,measures=?,temporary=? where id=?
                        """,
                        "MAJOR".equals(body.levelCode())
                                ? "PENDING_MAJOR_CONFIRM"
                                : "PENDING_RECTIFY",
                        body.levelCode(),
                        body.categoryCode(),
                        body.respOrgId(),
                        body.respPersonId(),
                        body.dueAt(),
                        body.measures(),
                        body.temporary(),
                        id);
            }
            default -> throw bad();
        }
        if (!"report".equals(action)) {
            if (!assigned(user, row)) throw denied();
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        public void beforeCommit(boolean readOnly) {
                            if (readOnly || !assigned(user, row)) throw denied();
                        }
                    });
        }
        if (db.update(
                        "update hazard.hazard set version=version+1,updated_at=?,updated_by=? where id=? and version=?",
                        now,
                        user.userId(),
                        id,
                        body.version())
                != 1) throw changed();
        return save(id, key, user, action, hash, false);
    }
}
