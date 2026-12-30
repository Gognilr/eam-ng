package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.PageResult;
import com.plant.eam.common.security.*;
import com.plant.eam.file.api.*;
import com.plant.eam.maint.api.WorkOrderClosed;
import com.plant.eam.maint.app.FailureChoices.*;
import com.plant.eam.maint.app.RepairDesk.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.OrgQueryApi;
import com.plant.eam.search.api.SearchIndexApi;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional
@NoDataScope(reason = "按每个案例的来源 WO、设备和位置实时过滤，审编另核专业在岗及原单写权，配置由 B01 校验分类")
public class FailureLibrary {
    private static final int MAX_PAGE_SIZE = 100;

    public record CaseRow(
            UUID id,
            UUID orderId,
            String docNo,
            UUID equipmentId,
            UUID classId,
            String code,
            String title,
            String status,
            boolean typical,
            int version,
            OffsetDateTime at) {}

    public record CaseHistory(
            int version,
            UUID actor,
            OffsetDateTime at,
            String action,
            String previousTitle,
            String title,
            List<String> tags,
            String comment) {}

    public record CaseDetail(
            CaseRow row,
            String phenomenon,
            String part,
            String mode,
            String cause,
            String measure,
            UUID completionId,
            List<String> tags,
            List<UUID> photos,
            List<CaseHistory> history,
            List<String> availableActions) {}

    public record CaseEdit(
            @NotNull @PositiveOrZero Integer version,
            @Size(max = 200) String title,
            List<@NotBlank @Size(max = 40) String> tags,
            @Size(max = 500) String comment,
            Boolean typical) {}

    public record CaseHint(
            UUID orderId,
            String docNo,
            String title,
            String phenomenon,
            String cause,
            String measure,
            boolean typical) {}

    private final WorkOrderService orders;
    private final RepairDesk desk;
    private final JdbcTemplate db;
    private final PermissionApi rights;
    private final UserScopeApi scopes;
    private final WorkOrderScope ownership;
    private final OrgQueryApi org;
    private final DataScopeChecker access;
    private final FailureChoices choices;
    private final EquipmentApi equipment;
    private final FileApi files;
    private final NotifyApi notify;
    private final AuditApi audit;
    private final FailureSearch source;
    private final SearchIndexApi search;
    private final Clock clock;

    FailureLibrary(
            WorkOrderService orders,
            RepairDesk desk,
            JdbcTemplate db,
            PermissionApi rights,
            UserScopeApi scopes,
            WorkOrderScope ownership,
            OrgQueryApi org,
            DataScopeChecker access,
            FailureChoices choices,
            EquipmentApi equipment,
            FileApi files,
            NotifyApi notify,
            AuditApi audit,
            FailureSearch source,
            SearchIndexApi search,
            Clock clock) {
        this.orders = orders;
        this.desk = desk;
        this.db = db;
        this.rights = rights;
        this.scopes = scopes;
        this.ownership = ownership;
        this.org = org;
        this.access = access;
        this.choices = choices;
        this.equipment = equipment;
        this.files = files;
        this.notify = notify;
        this.audit = audit;
        this.source = source;
        this.search = search;
        this.clock = clock;
    }

    // 已有 Q-653 关单事务唯一写候选。重放只按原案例事件号通知，不能生成另一份候选。
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void pending(WorkOrderClosed event) {
        db.query(
                """
                select c.id,w.owner_org_id from maint.fault_case c join maint.work_order w on w.id=c.source_wo_id
                where c.status='CANDIDATE' and w.status='CLOSED' and w.id=? and w.equipment_id=? and w.closed_at=?
                """,
                r -> {
                    notify.publishEvent(
                            new NotifyEventCommand(
                                    r.getObject(1, UUID.class),
                                    "maint.case.pending-review",
                                    Map.of("ownerOrgId", r.getObject(2, UUID.class)),
                                    "WO",
                                    event.workOrderId()));
                },
                event.workOrderId(),
                event.equipmentId(),
                event.closedAt());
    }

    public List<DeskOption> phenomena(UUID id) {
        var u = orders.principal();
        if (!rights.has(u.userId(), "maint:wo:create")
                && !rights.has(u.userId(), "maint:config:edit")) throw denied();
        return choices.phenomena(id);
    }

    public FailureSetup setup(UUID id) {
        return choices.setup(orders.principal(), id);
    }

    public FailureSetup change(UUID id, FailureChange input) {
        return choices.change(orders.principal(), id, input);
    }

    public List<FailureChoice> options(UUID id) {
        var u = desk.actor(false);
        var r = orders.load(id, false);
        var result = choices.choices(u, equipment.get(r.device()));
        if (desk.actor(false) != u || !r.equals(orders.load(id, false))) throw stale();
        return result;
    }

    private UserPrincipal actor(boolean mobile) {
        var u = desk.actor(mobile);
        if (!rights.has(u.userId(), "maint:case:view")) throw denied();
        return u;
    }

    private boolean reviewer(UserPrincipal u, UUID order, String specialty) {
        return u.deviceId() == null
                && rights.has(u.userId(), "maint:case:review")
                && org.currentPostOrgUnitIds(u.personId()).contains(u.orgUnitId())
                && org.specialtyCodes(u.personId()).contains(specialty)
                && ownership
                        .scopeOf(order)
                        .filter(
                                d ->
                                        scopes.scopeOf(u.userId(), "WO", true)
                                                .includesDocument(order, d, true))
                        .isPresent();
    }

    private List<CaseRow> rows(
            UserPrincipal u,
            UUID id,
            UUID order,
            UUID type,
            String code,
            String status,
            String keyword,
            boolean typical) {
        return db
                .query(
                        """
                select c.*,w.location_id,w.specialty_code,p.code from maint.fault_case c
                join maint.work_order w on w.id=c.source_wo_id and w.equipment_id=c.equipment_id and w.status='CLOSED'
                join maint.wo_execution x on x.id=c.completion_id and x.wo_id=w.id and x.action='complete'
                left join maint.wo_pick p on p.wo_id=w.id and p.kind='PHENOMENON' and p.version=0 and p.class_id=c.class_id
                where (cast(? as uuid) is null or c.id=?) and (cast(? as uuid) is null or w.id=?)
                  and (cast(? as uuid) is null or c.class_id=?) and (cast(? as text) is null or p.code=?)
                  and (cast(? as text) is null or c.status=?) and (not ? or c.typical)
                  and strpos(lower(concat_ws(' ',c.source_wo_no,c.title,c.phenomenon,c.cause,c.measure,w.fault_part_name,
                    array_to_string(c.tags,' '))),lower(?))>0
                order by c.typical desc,c.updated_at desc,c.id
                """,
                        (r, n) -> {
                            var wo = r.getObject("source_wo_id", UUID.class);
                            var asset = r.getObject("equipment_id", UUID.class);
                            String state = r.getString("status");
                            if (!access.canRead("WO", wo)
                                    || !access.canRead("EQUIPMENT", asset)
                                    || !access.canRead(
                                            "ASSET_LOCATION",
                                            r.getObject("location_id", UUID.class))
                                    || !"APPROVED".equals(state)
                                            && !reviewer(u, wo, r.getString("specialty_code")))
                                return null;
                            return new CaseRow(
                                    r.getObject("id", UUID.class),
                                    wo,
                                    r.getString("source_wo_no"),
                                    asset,
                                    r.getObject("class_id", UUID.class),
                                    r.getString("code"),
                                    r.getString("title"),
                                    state,
                                    r.getBoolean("typical"),
                                    r.getInt("version"),
                                    r.getObject("updated_at", OffsetDateTime.class));
                        },
                        id,
                        id,
                        order,
                        order,
                        type,
                        type,
                        code,
                        code,
                        status,
                        status,
                        typical,
                        Objects.toString(keyword, "").strip())
                .stream()
                .filter(Objects::nonNull)
                .toList();
    }

    public PageResult<CaseRow> list(
            UUID order,
            UUID type,
            String status,
            String keyword,
            boolean typical,
            int page,
            int size) {
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) throw bad();
        var u = actor(false);
        var all = rows(u, null, order, type, null, status, keyword, typical);
        if (actor(false) != u) throw denied();
        return new PageResult<>(
                all.stream().skip((long) (page - 1) * size).limit(size).toList(),
                all.size(),
                page,
                size);
    }

    private CaseRow one(UserPrincipal u, UUID id) {
        if (id == null) throw absent();
        return rows(u, id, null, null, null, null, null, false).stream()
                .findFirst()
                .orElseThrow(WorkOrderService::absent);
    }

    public List<CaseHint> recommend(
            boolean mobile, UUID order, UUID asset, UUID type, String code) {
        var u = actor(mobile);
        if (order != null) {
            var w = orders.load(order, false);
            if (!rights.has(u.userId(), "maint:wo:evaluate")) throw denied();
            var picks =
                    db.queryForList(
                            """
                    select code from maint.wo_pick where wo_id=? and version=0 and kind='PHENOMENON' and class_id=?
                    """,
                            String.class,
                            order,
                            equipment.get(w.device()).classId());
            if (picks.isEmpty()) return List.of();
            asset = w.device();
            code = picks.getFirst();
        }
        if (blank(code)) throw bad();
        if (asset != null) {
            if (order == null && !rights.has(u.userId(), "maint:wo:create")) throw denied();
            var e = equipment.get(asset);
            if (order == null) choices.requirePhenomenon(e, code);
            type = e.classId();
        } else {
            if (type == null || choices.phenomena(type).stream().noneMatch(match(code)))
                throw absent();
        }
        var result =
                rows(u, null, null, type, code, "APPROVED", null, false).stream()
                        .map(
                                row ->
                                        db.queryForObject(
                                                """
                        select phenomenon,cause,measure from maint.fault_case where id=? and status='APPROVED' and version=?
                        """,
                                                (r, n) ->
                                                        new CaseHint(
                                                                row.orderId(),
                                                                row.docNo(),
                                                                row.title(),
                                                                r.getString(1),
                                                                r.getString(2),
                                                                r.getString(3),
                                                                row.typical()),
                                                row.id(),
                                                row.version()))
                        .toList();
        if (actor(mobile) != u) throw denied();
        return result;
    }

    private static java.util.function.Predicate<DeskOption> match(String code) {
        return v -> v.code().equals(code);
    }

    private List<UUID> photos(CaseRow row) {
        var ids =
                db.queryForList(
                        "select unnest(photo_ids) from maint.fault_case where id=?",
                        UUID.class,
                        row.id());
        if (ids.isEmpty()) return List.of();
        return files.forDocument("WO", row.orderId()).stream()
                .filter(
                        f ->
                                ids.contains(f.id())
                                        && "PHOTO".equals(f.category())
                                        && f.mimeType() != null
                                        && f.mimeType().startsWith("image/"))
                .map(FileInfo::id)
                .toList();
    }

    public ReportImage image(UUID id, UUID file) {
        var u = actor(false);
        var row = one(u, id);
        if (!photos(row).contains(file)) throw absent();
        var image = files.content(file, true);
        if (!row.equals(one(actor(false), id))) throw stale();
        return new ReportImage(
                image.mimeType(), Base64.getEncoder().encodeToString(image.content()));
    }

    public CaseDetail get(UUID id) {
        var u = actor(false);
        var row = one(u, id);
        var original = orders.load(row.orderId(), false);
        var canReview = reviewer(u, row.orderId(), original.specialty());
        var actions =
                !canReview
                        ? List.<String>of()
                        : switch (row.status()) {
                            case "CANDIDATE" -> List.of("approve", "reject");
                            case "APPROVED" -> List.of("set-typical");
                            default -> List.<String>of();
                        };
        var history =
                canReview
                        ? db.query(
                                """
                select * from maint.fault_case_revision where case_id=? order by version
                """,
                                (r, n) ->
                                        new CaseHistory(
                                                r.getInt("version"),
                                                r.getObject("actor", UUID.class),
                                                r.getObject("acted_at", OffsetDateTime.class),
                                                r.getString("action"),
                                                r.getString("previous_title"),
                                                r.getString("title"),
                                                List.of((String[]) r.getArray("tags").getArray()),
                                                r.getString("comment")),
                                id)
                        : List.<CaseHistory>of();
        var tags =
                db.queryForList(
                        "select unnest(tags) from maint.fault_case where id=?", String.class, id);
        var photos = photos(row);
        var detail =
                db.queryForObject(
                        """
                select c.*,a.details->'record'->>'part' as part,a.details->'record'->>'mode' as mode
                from maint.fault_case c join maint.wo_execution x on x.id=c.completion_id and x.wo_id=c.source_wo_id
                join maint.wo_action a on a.wo_id=x.wo_id and a.version=x.version and a.action='complete'
                where c.id=? and c.version=?
                """,
                        (r, n) ->
                                new CaseDetail(
                                        row,
                                        r.getString("phenomenon"),
                                        r.getString("part"),
                                        r.getString("mode"),
                                        r.getString("cause"),
                                        r.getString("measure"),
                                        r.getObject("completion_id", UUID.class),
                                        tags,
                                        photos,
                                        history,
                                        actions),
                        id,
                        row.version());
        if (u != actor(false) || !row.equals(one(u, id))) throw stale();
        return detail;
    }

    public CaseRow act(UUID id, String action, CaseEdit input) {
        var u = actor(false);
        var row = one(u, id);
        var w = orders.load(row.orderId(), true);
        if (!reviewer(u, row.orderId(), w.specialty())) throw absent();
        if (row.version() != input.version()) throw stale();
        String status;
        String title = row.title();
        boolean typical = false;
        List<String> tags;
        if ("set-typical".equals(action)) {
            if (!"APPROVED".equals(row.status())
                    || input.typical() == null
                    || input.typical() == row.typical()
                    || input.title() != null
                    || input.tags() != null) throw stale();
            status = row.status();
            typical = input.typical();
            tags =
                    db.queryForList(
                            "select unnest(tags) from maint.fault_case where id=?",
                            String.class,
                            id);
        } else {
            if (!"CANDIDATE".equals(row.status()) || !Set.of("approve", "reject").contains(action))
                throw stale();
            boolean approved = "approve".equals(action);
            if (!approved && blank(input.comment())) throw bad();
            status = approved ? "APPROVED" : "ARCHIVED";
            if (approved && !blank(input.title())) title = input.title().strip();
            tags =
                    approved && input.tags() != null
                            ? input.tags().stream().map(String::strip).distinct().toList()
                            : List.of();
        }
        var at = OffsetDateTime.now(clock);
        var array =
                db.execute(
                        (org.springframework.jdbc.core.ConnectionCallback<java.sql.Array>)
                                c -> c.createArrayOf("varchar", tags.toArray(String[]::new)));
        if (db.update(
                        """
                update maint.fault_case set title=?,tags=?,status=?,typical=?,updated_by=?,updated_at=?,version=version+1,
                    reviewer_id=coalesce(reviewer_id,?), reviewed_at=coalesce(reviewed_at,?)
                where id=? and version=? and status=?
                """,
                        title,
                        array,
                        status,
                        typical,
                        u.userId(),
                        at,
                        u.userId(),
                        at,
                        id,
                        input.version(),
                        row.status())
                != 1) throw stale();
        db.update(
                """
                insert into maint.fault_case_revision(case_id,version,actor,acted_at,action,previous_title,title,tags,comment)
                values(?,?,?,?,?,?,?,?,?)
                """,
                id,
                row.version() + 1,
                u.userId(),
                at,
                action,
                row.title(),
                title,
                array,
                input.comment());
        audit.log(
                new AuditCommand(
                        "BUSINESS",
                        "maint.case." + action,
                        "maint",
                        "WO",
                        row.orderId(),
                        u.userId(),
                        u.getUsername(),
                        "故障案例审核",
                        Map.of("caseId", id, "version", row.version() + 1, "typical", typical)));
        if ("APPROVED".equals(status)) {
            var doc =
                    source.readableDocuments(u.userId(), Set.of(row.orderId())).get(row.orderId());
            if (doc == null) throw absent();
            search.upsert(doc);
        }
        if (actor(false) != u || !reviewer(u, row.orderId(), w.specialty())) throw absent();
        return one(u, id);
    }
}
