package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.DictionaryApi;
import com.plant.eam.contractor.api.ExecutionDirectory;
import com.plant.eam.contractor.api.ExecutionDirectory.CompanyChoice;
import com.plant.eam.file.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.spare.api.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "台账按可见组织预选，逐单复核 WO、原实物与位置。命令重核当前用户、设备、权限、版本和回执")
public class RepairDesk {
    private static final int MAX_PAGE_SIZE = 100;
    private static final int SYMPTOM_LENGTH = 500;

    public record DeskOption(String code, String name) {}

    public record RepairTarget(
            UUID equipmentId,
            UUID locationId,
            UUID installationId,
            String code,
            String name,
            String tag,
            OffsetDateTime occurredAt,
            List<DeskOption> phenomena,
            List<DeskOption> priorities) {}

    public record ReportPhoto(
            @NotNull UUID fileId, @Pattern(regexp = "[a-fA-F0-9]{64}") String sha256) {}

    public record DraftWrite(
            @NotNull @Valid FaultReport report,
            String priority,
            String phenomenon,
            @NotNull List<@NotNull @Valid ReportPhoto> photos) {}

    public record DeskReceipt(
            UUID id, int appliedVersion, OffsetDateTime receivedAt, boolean replayed) {}

    public record DeskRow(
            UUID id,
            String docNo,
            String status,
            String type,
            String priority,
            String equipmentCode,
            String tagNo,
            String symptom,
            String unit,
            OffsetDateTime responseDueAt,
            OffsetDateTime finishDueAt,
            OffsetDateTime takenAt,
            boolean responseOverdue) {}

    public record DeskStep(
            int version,
            String action,
            String status,
            String reason,
            OffsetDateTime at,
            UUID actor,
            UUID organization,
            String unit,
            String mode,
            BigDecimal estimate,
            BigDecimal hours,
            Boolean shutdown,
            String description,
            UUID approval) {}

    public record DeskMaterial(String store, String item, String unit, String quantity) {}

    public record DeskDetail(
            WorkView order,
            String type,
            String priority,
            String source,
            UUID anomalyId,
            UUID occurrenceId,
            String unit,
            UUID recommendedOrgId,
            UUID recommendedCompanyId,
            List<CompanyChoice> companies,
            List<DeskStep> steps,
            List<UUID> reportPhotos,
            OffsetDateTime takenAt,
            String notice,
            List<String> availableActions) {}

    public record FieldStep(String action, String status, String reason, OffsetDateTime at) {}

    public record FieldOrder(
            DeskRow row,
            int version,
            UUID anomalyId,
            String notice,
            List<UUID> reportPhotos,
            List<FieldStep> steps,
            List<String> availableActions) {}

    public record FieldAction(
            @NotNull @PositiveOrZero Integer version, @Size(max = 500) String reason) {}

    public record ReportImage(String mimeType, String base64) {}

    private static final Set<String> FIELD = Set.of("submit", "take", "refuse");
    private static final Map<String, String> RIGHTS =
            Map.ofEntries(
                    Map.entry("create", "create"),
                    Map.entry("describe", "create"),
                    Map.entry("submit", "create"),
                    Map.entry("confirm-shutdown", "territory"),
                    Map.entry("territory-confirm", "territory"),
                    Map.entry("confirm-repair", "evaluate"),
                    Map.entry("evaluate", "evaluate"),
                    Map.entry("reject", "evaluate"),
                    Map.entry("to-backlog", "evaluate"),
                    Map.entry("to-project", "evaluate"),
                    Map.entry("continue-evaluation", "evaluate"),
                    Map.entry("dispatch", "dispatch"),
                    Map.entry("reassign", "dispatch"),
                    Map.entry("take", "take"),
                    Map.entry("refuse", "take"),
                    Map.entry("return", "return"),
                    Map.entry("cancel", "create"));

    private final WorkOrderService orders;
    private final WorkOrigins origins;
    private final FailureChoices choices;
    private final WorkOrderScope ownership;
    private final JdbcTemplate db;
    private final EquipmentApi equipment;
    private final LocationApi locations;
    private final EquipmentOccurrenceApi occurrences;
    private final UserScopeApi scopes;
    private final DataScopeChecker access;
    private final PermissionApi rights;
    private final SideStockChoices materials;
    private final SideStockApi stock;
    private final OrgQueryApi org;
    private final MobileIdentityApi terminals;
    private final UserQueryApi users;
    private final FileApi files;
    private final ReportFiles reports;
    private final VerificationPhotoApi mobilePhotos;
    private final ExecutionDirectory directory;
    private final DictionaryApi dictionary;
    private final ObjectMapper json;
    private final Clock clock;

    RepairDesk(
            ReportFiles reports,
            FailureChoices choices,
            WorkOrderService orders,
            WorkOrigins origins,
            WorkOrderScope ownership,
            JdbcTemplate db,
            EquipmentApi equipment,
            LocationApi locations,
            EquipmentOccurrenceApi occurrences,
            UserScopeApi scopes,
            DataScopeChecker access,
            PermissionApi rights,
            SideStockChoices materials,
            SideStockApi stock,
            OrgQueryApi org,
            MobileIdentityApi terminals,
            UserQueryApi users,
            FileApi files,
            VerificationPhotoApi mobilePhotos,
            ExecutionDirectory directory,
            DictionaryApi dictionary,
            ObjectMapper json,
            Clock clock) {
        this.orders = orders;
        this.choices = choices;
        this.ownership = ownership;
        this.origins = origins;
        this.db = db;
        this.equipment = equipment;
        this.locations = locations;
        this.occurrences = occurrences;
        this.scopes = scopes;
        this.access = access;
        this.rights = rights;
        this.materials = materials;
        this.stock = stock;
        this.org = org;
        this.terminals = terminals;
        this.users = users;
        this.files = files;
        this.reports = reports;
        this.mobilePhotos = mobilePhotos;
        this.directory = directory;
        this.dictionary = dictionary;
        this.json = json;
        this.clock = clock;
    }

    UserPrincipal actor(boolean mobile) {
        var u = orders.actor();
        if (!mobile) {
            if (u.deviceId() != null) throw denied();
            return u;
        }
        if (u.deviceId() == null
                || u.loginType() == null
                || !Set.of("QR_PIN", "CARD_PIN", "PASSWORD").contains(u.loginType())
                || !("EX_PAD".equals(u.deviceKind()) && "SHARED".equals(u.deviceMode())
                        || "EX_PHONE".equals(u.deviceKind())
                                && ("SHARED".equals(u.deviceMode())
                                        || "PERSONAL".equals(u.deviceMode())))
                || !terminals.currentUserWithinTerminalScope()) throw denied();
        var t = terminals.currentTerminal();
        var account = users.user(u.userId()).orElseThrow(WorkOrderService::denied);
        var p = org.personForSync(u.personId()).orElseThrow(WorkOrderService::denied);
        if (!account.active()
                || !u.userId().equals(account.id())
                || !u.personId().equals(account.personId())
                || !u.orgUnitId().equals(account.orgUnitId())
                || !u.orgUnitId().equals(p.orgUnitId())
                || !u.personId().equals(p.id())
                || !"ACTIVE".equals(p.status())
                || !"ACTIVE".equals(t.status())
                || !u.deviceId().equals(t.deviceId())
                || !u.deviceKind().equals(t.deviceKind())
                || !u.deviceMode().equals(t.mode())
                || "SHARED".equals(t.mode()) && t.ownerOrgId() == null
                || "PERSONAL".equals(t.mode()) && !u.userId().equals(t.ownerUserId()))
            throw denied();
        return u;
    }

    private boolean has(UserPrincipal u, String right) {
        return rights.has(u.userId(), right);
    }

    List<DeskOption> options(String code, String specialty) {
        return dictionary.all().stream()
                .filter(t -> code.equals(t.code()))
                .flatMap(t -> t.items().stream())
                .filter(
                        v ->
                                v.enabled()
                                        && (v.extra().get("specialty") == null
                                                || Objects.equals(
                                                        specialty, v.extra().get("specialty"))))
                .map(v -> new DeskOption(v.code(), v.name()))
                .toList();
    }

    public RepairTarget target(boolean mobile, String code, boolean location, OffsetDateTime at) {
        var u = actor(mobile);
        if (!has(u, "maint:wo:create")) throw denied();
        var now = OffsetDateTime.now(clock);
        if (blank(code) || at != null && at.isAfter(now)) throw bad();
        var when = at == null ? now : at;
        var e =
                location
                        ? equipment
                                .installedAt(
                                        locations
                                                .byTag(code.strip())
                                                .orElseThrow(WorkOrderService::absent)
                                                .id())
                                .orElseThrow(WorkOrderService::absent)
                        : equipment.byCode(code.strip()).orElseThrow(WorkOrderService::absent);
        if (e.locationId() == null || e.ownerOrgId() == null) throw missing("在位实物");
        var match = occurrences.require(e.id(), e.locationId(), when);
        var scope =
                new DocumentScope(
                        Set.of(e.ownerOrgId()),
                        e.specialtyCode(),
                        e.domainCode(),
                        true,
                        true,
                        true);
        if (!scopes.scopeOf(u.userId(), "WO", true).includesDocument(null, scope, true))
            throw absent();
        return new RepairTarget(
                e.id(),
                e.locationId(),
                match.installationId(),
                e.equipCode(),
                e.name(),
                match.tagNo(),
                when,
                choices.phenomena(e),
                options("WO_PRIORITY", null));
    }

    private boolean visible(UUID id, UUID device, UUID place) {
        return access.canRead("WO", id)
                && access.canRead("EQUIPMENT", device)
                && access.canRead("ASSET_LOCATION", place);
    }

    private String name(UUID id) {
        return id == null ? null : org.unit(id).name();
    }

    private DeskRow row(UUID id) {
        return db.queryForObject(
                """
                select * from maint.work_order where id=?
                """,
                (r, n) -> {
                    if (!visible(
                            id,
                            r.getObject("equipment_id", UUID.class),
                            r.getObject("location_id", UUID.class))) throw absent();
                    var taken = r.getObject("taken_at", OffsetDateTime.class);
                    var due = r.getObject("response_due_at", OffsetDateTime.class);
                    return new DeskRow(
                            id,
                            r.getString("doc_no"),
                            r.getString("status"),
                            r.getString("wo_type_code"),
                            r.getString("priority_code"),
                            r.getString("equipment_code"),
                            r.getString("tag_no"),
                            r.getString("symptom"),
                            name(r.getObject("exec_org_id", UUID.class)),
                            due,
                            r.getObject("finish_due_at", OffsetDateTime.class),
                            taken,
                            due != null
                                    && (taken != null
                                            ? taken.isAfter(due)
                                            : !Set.of("CANCELLED", "REJECTED", "VOIDED", "CLOSED")
                                                            .contains(r.getString("status"))
                                                    && OffsetDateTime.now(clock).isAfter(due)));
                },
                id);
    }

    private static String array(Collection<UUID> values) {
        return "{" + String.join(",", values.stream().map(UUID::toString).toList()) + "}";
    }

    public PageResult<DeskRow> list(
            boolean mobile, boolean mine, String status, String keyword, int page, int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) throw bad();
        var u = actor(mobile);
        var scope = scopes.scopeOf(u.userId(), "WO", false);
        var orgs = array(scope.orgIds());
        var units = array(org.currentPostOrgUnitIds(u.personId()));
        var filter = blank(keyword) ? "" : keyword.strip();
        var ids =
                db
                        .query(
                                """
                select id,equipment_id,location_id from maint.work_order
                where (? or owner_org_id=any(cast(? as uuid[])) or exec_org_id=any(cast(? as uuid[]))
                          or id=any(cast(? as uuid[])))
                  and (not ? or applicant_id=? or executor_id=? or dispatcher_id=?
                       or (status='PENDING_TAKE' and exec_org_id=any(cast(? as uuid[])) and ?))
                  and (cast(? as text) is null or status=?)
                  and strpos(lower(concat_ws(' ',doc_no,equipment_code,tag_no,symptom)),lower(?))>0
                order by updated_at desc,id
                """,
                                (r, n) ->
                                        visible(
                                                        r.getObject(1, UUID.class),
                                                        r.getObject(2, UUID.class),
                                                        r.getObject(3, UUID.class))
                                                ? r.getObject(1, UUID.class)
                                                : null,
                                scope.allOrganizations(),
                                orgs,
                                orgs,
                                scope.participantDocIdsArray(),
                                mine,
                                u.userId(),
                                u.userId(),
                                u.userId(),
                                units,
                                has(u, "maint:wo:take"),
                                status,
                                status,
                                filter)
                        .stream()
                        .filter(Objects::nonNull)
                        .toList();
        var result =
                ids.stream().skip((long) (page - 1) * size).limit(size).map(this::row).toList();
        if (actor(mobile) != u
                || !scope.grants().equals(scopes.scopeOf(u.userId(), "WO", false).grants()))
            throw denied();
        return new PageResult<>(result, ids.size(), page, size);
    }

    private static UUID uuid(Object value) {
        if (value == null) return null;
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private List<DeskStep> history(UUID id) {
        return db.query(
                """
                select a.*,a.details->>'reason' as reason,case when a.action in ('dispatch','reassign') then a.details->>'execOrgId' end as unit_id,
                    case when a.action in ('evaluate','confirm-repair','continue-evaluation') then a.details->>'repairMode' end as mode,
                    case when a.action in ('evaluate','confirm-repair','continue-evaluation') then a.details->>'estCostTotal' end as amount,
                    case when a.action in ('evaluate','continue-evaluation') then a.details->>'estimatedHours' end as hours,
                    case when a.action in ('territory-confirm','confirm-shutdown') then a.details->>'needShutdown' end as shutdown,
                    case when a.action in ('create','describe') then a.details->>'symptom' end as description,coalesce(p.instance_id,cast(a.details->>'instanceId' as uuid)) as approval
                from maint.wo_action a left join maint.wo_approval p on a.wo_id=p.wo_id and a.version=p.version
                where a.wo_id=? order by a.version
                """,
                (r, n) -> {
                    var unit = uuid(r.getString("unit_id"));
                    return new DeskStep(
                            r.getInt("version"),
                            r.getString("action"),
                            r.getString("to_state"),
                            r.getString("reason"),
                            r.getObject("acted_at", OffsetDateTime.class),
                            r.getObject("actor", UUID.class),
                            unit,
                            name(unit),
                            r.getString("mode"),
                            r.getBigDecimal("amount"),
                            r.getBigDecimal("hours"),
                            r.getString("shutdown") == null ? null : r.getBoolean("shutdown"),
                            r.getString("description"),
                            r.getObject("approval", UUID.class));
                },
                id);
    }

    private UUID anomaly(UserPrincipal u, UUID id) {
        return origins.origin(id)
                .map(o -> o.request().anomalyId())
                .filter(k -> has(u, "inspection:anomaly:view") && origins.visible(k))
                .orElse(null);
    }

    private List<UUID> photos(UUID id) {
        var chosen =
                db.queryForList(
                        "select file_id from maint.wo_report_photo where wo_id=? order by file_id",
                        UUID.class,
                        id);
        if (chosen.isEmpty()) return List.of();
        return files.forDocument("WO", id).stream()
                .filter(f -> chosen.contains(f.id()) && "PHOTO".equals(f.category()))
                .map(FileInfo::id)
                .toList();
    }

    private String notice(WorkView w) {
        if (w.blockedReason() != null) return w.blockedReason();
        if ("DRAFT".equals(w.status())
                && (w.estCostTotal() == null || w.needShutdown() == null || w.repairMode() == null))
            return "维修方式、预估费用或停机需求待核。若规则要求确认，请联系专业岗与属地岗。";
        if ("PENDING_APPROVAL".equals(w.status())) return "请在我的审批按本人待办处理。";
        return null;
    }

    public DeskDetail detail(UUID id) {
        var u = actor(false);
        var order = orders.get(id);
        var r = orders.load(id, false);
        var row = row(id);
        var available = order.availableActions().stream().filter(RIGHTS::containsKey).toList();
        boolean dispatch = available.contains("dispatch") || available.contains("reassign");
        var companies =
                dispatch && "OUTSOURCE".equals(r.mode())
                        ? directory.choices(id, r.owner(), r.specialty())
                        : List.<CompanyChoice>of();
        var advice = dispatch ? orders.preview(r, "MAINT_DISPATCH") : Map.<String, Object>of();
        var recommended = uuid(advice.get("execOrgId"));
        var company = uuid(advice.get("execContractorId"));
        var origin = anomaly(u, id);
        var actions = new ArrayList<>(available);
        if (has(u, "spare:side:view") && has(u, "spare:side:manage")) actions.add("materials");
        var result =
                new DeskDetail(
                        order,
                        r.type(),
                        r.priority(),
                        r.source(),
                        origin,
                        origin == null
                                ? null
                                : origins.origin(id).orElseThrow().request().occurrenceId(),
                        row.unit(),
                        order.units().stream().anyMatch(o -> o.id().equals(recommended))
                                ? recommended
                                : null,
                        companies.stream()
                                        .anyMatch(
                                                c ->
                                                        c.id().equals(company)
                                                                && c.linkedOrgId() != null)
                                ? company
                                : null,
                        companies,
                        history(id),
                        photos(id),
                        row.takenAt(),
                        notice(order),
                        List.copyOf(actions));
        if (actor(false) != u || !visible(id, r.device(), r.place())) throw absent();
        return result;
    }

    public List<DeskMaterial> materials(UUID id, String search) {
        var u = actor(false);
        var r = orders.load(id, false);
        var result =
                materials.choices().stream()
                        .filter(c -> blank(search) || c.itemName().contains(search.strip()))
                        .map(
                                c ->
                                        new DeskMaterial(
                                                c.storeName(),
                                                c.itemName(),
                                                c.unit(),
                                                Objects.toString(
                                                        stock.read(c.storeId(), c.itemId())
                                                                .quantity(),
                                                        "待核")))
                        .toList();
        if (actor(false) != u || !visible(id, r.device(), r.place())) throw absent();
        return result;
    }

    public FieldOrder field(UUID id) {
        var u = actor(true);
        var order = orders.get(id);
        var result =
                new FieldOrder(
                        row(id),
                        order.version(),
                        anomaly(u, id),
                        notice(order),
                        photos(id),
                        order.history().stream()
                                .map(
                                        s ->
                                                new FieldStep(
                                                        s.action(),
                                                        s.toState(),
                                                        s.reason(),
                                                        s.at()))
                                .toList(),
                        order.availableActions().stream().filter(FIELD::contains).toList());
        if (actor(true) != u || !visible(id, order.equipmentId(), order.locationId()))
            throw absent();
        return result;
    }

    public ReportImage image(boolean mobile, UUID id, UUID file) {
        var u = actor(mobile);
        var work = orders.load(id, false);
        if (!photos(id).contains(file)) {
            var bound =
                    Boolean.TRUE.equals(
                            db.queryForObject(
                                    """
                    select exists(select 1 from maint.wo_completion_record c join maint.wo_execution x
                      on x.wo_id=c.wo_id and x.action='complete' and x.proof->'sources'->'PHOTO'->>'id'=c.id::text
                        and x.proof->>'photo'=c.photo_id::text and c.wo_version<x.version
                      where c.wo_id=? and c.equipment_id=? and c.photo_id=?)
                    """,
                                    Boolean.class,
                                    id,
                                    work.device(),
                                    file));
            if (!bound
                    || files.forDocument("WO", id).stream()
                            .noneMatch(
                                    f ->
                                            file.equals(f.id())
                                                    && "PHOTO".equals(f.category())
                                                    && f.mimeType() != null
                                                    && f.mimeType().startsWith("image/")))
                throw absent();
        }
        var data = files.content(file, true);
        if (actor(mobile) != u || !visible(id, work.device(), work.place())) throw absent();
        return new ReportImage(data.mimeType(), Base64.getEncoder().encodeToString(data.content()));
    }

    private void require(UserPrincipal u, String action) {
        if (!RIGHTS.containsKey(action)
                || !has(u, "maint:wo:" + RIGHTS.get(action))
                || !org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId())) throw denied();
    }

    String digest(Object... values) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(json.writeValueAsBytes(values)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private WorkView create(UserPrincipal u, DraftWrite draft) {
        var input = draft.report();
        String chosen = null;
        if (draft.phenomenon() != null) {
            var item =
                    choices.requirePhenomenon(
                            equipment.get(input.equipmentId()), draft.phenomenon());
            chosen = item.name();
            var symptom =
                    item.name().equals(input.symptom())
                            ? item.name()
                            : item.name() + " · " + input.symptom();
            if (symptom.length() > SYMPTOM_LENGTH) throw bad();
            input =
                    new FaultReport(
                            input.equipmentId(),
                            input.locationId(),
                            input.installationId(),
                            input.occurredAt(),
                            symptom);
        }
        var order = orders.create(input, "FAULT", "REPORT", draft.priority());
        if (chosen != null) choices.report(order, draft.phenomenon(), chosen);
        var ids = new HashSet<UUID>();
        for (var photo :
                draft.photos().stream()
                        .sorted(Comparator.comparing(ReportPhoto::fileId))
                        .toList()) {
            if (!ids.add(photo.fileId())) throw bad();
            if (u.deviceId() == null
                    ? photo.sha256() != null
                    : photo.sha256() == null
                            || !mobilePhotos.temporary(
                                    photo.fileId(), photo.sha256().toLowerCase(Locale.ROOT)))
                throw absent();
            reports.bind(u.userId(), order.id(), photo.fileId());
            db.update(
                    "insert into maint.wo_report_photo(wo_id,file_id,sha256) values(?,?,?)",
                    order.id(),
                    photo.fileId(),
                    photo.sha256());
        }
        if (!ids.isEmpty()
                && !files.forDocument("WO", order.id()).stream()
                        .filter(
                                f ->
                                        "PHOTO".equals(f.category())
                                                && f.mimeType() != null
                                                && f.mimeType().startsWith("image/"))
                        .map(FileInfo::id)
                        .toList()
                        .containsAll(ids)) throw absent();
        return order;
    }

    public DeskReceipt write(
            boolean mobile, UUID key, UUID id, String action, DraftWrite draft, WorkCommand body) {
        var u = actor(mobile);
        if (key == null
                || (draft != null) != ("create".equals(action))
                || (draft != null) != (id == null)
                || mobile && draft == null && !FIELD.contains(action)) throw bad();
        require(u, action);
        String hash = digest(id, action, draft, body);
        db.queryForList("select pg_advisory_xact_lock(hashtextextended(cast(? as text),3))", key);
        var old =
                db.query(
                        """
                select * from maint.wo_request where request_id=?
                """,
                        (r, n) -> {
                            if (!u.userId().equals(r.getObject("actor", UUID.class))
                                    || !Objects.equals(
                                            u.deviceId(), r.getObject("device_id", UUID.class)))
                                throw absent();
                            if (!hash.equals(r.getString("digest"))) throw stale();
                            return new DeskReceipt(
                                    r.getObject("wo_id", UUID.class),
                                    r.getInt("applied_version"),
                                    r.getObject("received_at", OffsetDateTime.class),
                                    true);
                        },
                        key);
        DeskReceipt receipt;
        State prior = id == null || !old.isEmpty() ? null : orders.load(id, true);
        DocumentScope before =
                prior == null ? null : ownership.scopeOf(id).orElseThrow(WorkOrderService::absent);
        if (!old.isEmpty()) {
            receipt = old.getFirst();
            var saved = orders.load(receipt.id(), true);
            if (Set.of("take", "refuse").contains(action)) {
                var atDispatch =
                        db.queryForObject(
                                """
                        select cast(details->>'execOrgId' as uuid) from maint.wo_action where wo_id=? and version<?
                        and action in ('dispatch','reassign') order by version desc limit 1
                        """,
                                UUID.class,
                                receipt.id(),
                                receipt.appliedVersion());
                if (!org.currentPostOrgUnitIds(u.personId()).contains(atDispatch)) throw absent();
            }
            if (Set.of("territory-confirm", "confirm-shutdown").contains(action)
                    && !org.currentPostOrgUnitIds(u.personId()).contains(saved.owner()))
                throw absent();
            if (Set.of(
                                    "confirm-repair",
                                    "evaluate",
                                    "reject",
                                    "to-backlog",
                                    "to-project",
                                    "continue-evaluation")
                            .contains(action)
                    && !org.specialtyCodes(u.personId()).contains(saved.specialty()))
                throw absent();
            if (saved.version() < receipt.appliedVersion()) throw stale();
        } else {
            if (draft != null) {
                var work = create(u, draft);
                receipt =
                        new DeskReceipt(
                                work.id(), work.version(), OffsetDateTime.now(clock), false);
            } else {
                if ("submit".equals(action)
                        && "DRAFT".equals(prior.status())
                        && !orders.get(id).availableActions().contains("submit")) throw absent();
                if ("submit".equals(action)
                        && "DRAFT".equals(prior.status())
                        && (prior.amount() == null
                                || prior.mode() == null
                                || prior.shutdown() == null)
                        && !orders.readyToSubmit(id)) throw missing("请核对项目分界、专业评估和属地停机依据，原稿已保留");
                int applied = orders.actForReceipt(id, action, body);
                receipt = new DeskReceipt(id, applied, OffsetDateTime.now(clock), false);
            }
            db.update(
                    """
                    insert into maint.wo_request(request_id,actor,device_id,digest,wo_id,applied_version,received_at)
                    values(?,?,?,?,?,?,?)
                    """,
                    key,
                    u.userId(),
                    u.deviceId(),
                    hash,
                    receipt.id(),
                    receipt.appliedVersion(),
                    receipt.receivedAt());
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        if (actor(mobile) != u) throw denied();
                        require(u, action);
                        if (prior != null) {
                            if (!scopes.scopeOf(u.userId(), "WO", true)
                                            .includesDocument(id, before, true)
                                    || !scopes.scopeOf(u.userId(), "WO", false)
                                            .includesDocument(id, before, false)) throw absent();
                            access.requireRead("EQUIPMENT", prior.device());
                            access.requireRead("ASSET_LOCATION", prior.place());
                            if (Set.of("take", "refuse").contains(action)
                                    && (!org.currentPostOrgUnitIds(u.personId())
                                                    .contains(prior.unit())
                                            || !"ACTIVE".equals(org.unit(prior.unit()).status())))
                                throw absent();
                            if (Set.of("territory-confirm", "confirm-shutdown").contains(action)
                                    && !org.currentPostOrgUnitIds(u.personId())
                                            .contains(prior.owner())) throw absent();
                            if (Set.of(
                                                    "confirm-repair",
                                                    "evaluate",
                                                    "reject",
                                                    "to-backlog",
                                                    "to-project",
                                                    "continue-evaluation")
                                            .contains(action)
                                    && !org.specialtyCodes(u.personId())
                                            .contains(prior.specialty())) throw absent();
                            if (Set.of("refuse", "reassign", "return").contains(action)) return;
                        }
                        access.requireWrite("WO", receipt.id());
                        access.requireRead("WO", receipt.id());
                    }
                });
        return receipt;
    }
}
