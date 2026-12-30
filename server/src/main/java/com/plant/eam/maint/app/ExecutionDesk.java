package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.EquipmentOccurrenceApi;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.contractor.api.ExecutionDirectory;
import com.plant.eam.contractor.api.ExecutionDirectory.CompanyChoice;
import com.plant.eam.file.api.*;
import com.plant.eam.maint.app.CompletionRecords.*;
import com.plant.eam.maint.app.RepairDesk.*;
import com.plant.eam.maint.app.SideMaterialRecords.*;
import com.plant.eam.maint.app.TemporaryRepairs.*;
import com.plant.eam.maint.app.WorkCosts.*;
import com.plant.eam.maint.app.WorkQuality.QualityItem;
import com.plant.eam.maint.app.WorkSupply.*;
import com.plant.eam.spare.api.SideAvailabilityApi.StockPosition;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import tools.jackson.databind.ObjectMapper;

@Service
@Transactional
@NoDataScope(reason = "实时核工单读写、本人、设备与安装位置，按原范围和责任方筛选办理依据")
public class ExecutionDesk {
    public record ExecutionInput(
            @NotNull @PositiveOrZero Integer version,
            @Size(max = 500) String text,
            @Valid RepairRecord repair,
            Boolean newFact,
            UUID original,
            @Valid CompletionLog completion,
            @Pattern(regexp = "[a-fA-F0-9]{64}") String photoHash,
            @Valid SideUsageLog usage,
            @Valid SideReturnLog returned,
            @Size(max = 16) String source,
            UUID storeId,
            UUID itemId,
            @Size(max = 255) String name,
            @Size(max = 20) String unit,
            @Size(max = 200) String reference,
            @Positive @Digits(integer = 10, fraction = 4) BigDecimal quantity,
            @Valid RateInput rate,
            LocalDate workDate,
            @PositiveOrZero @Digits(integer = 8, fraction = 2) BigDecimal price,
            @Size(max = 32) String coefficient,
            UUID companyId,
            UUID photoId,
            LocalDate expectedBack,
            @Size(max = 500) String accessories,
            List<@NotNull Integer> ratings) {}

    public record AcceptanceStep(
            int roundNumber,
            int level,
            String name,
            String result,
            UUID completionId,
            UUID signatureId,
            List<Integer> ratings,
            String opinion,
            OffsetDateTime at) {}

    public record SentRepair(
            UUID companyId,
            String company,
            String content,
            String accessories,
            LocalDate expectedBack,
            UUID photoId) {}

    public record RepairProgress(
            UUID passId,
            String status,
            LocalDate expectedBack,
            boolean overdue,
            String returnCheck) {}

    public record ExecutionView(
            UUID id,
            String number,
            int version,
            String status,
            UUID equipmentId,
            UUID installationId,
            String equipmentCode,
            String tag,
            OffsetDateTime finishDueAt,
            String notice,
            List<String> availableActions,
            List<DeskOption> reasons,
            List<DeskOption> trades,
            List<DeskOption> coefficients,
            List<StockPosition> positions,
            List<FitPart> parts,
            List<String> unavailable,
            List<Movement> movements,
            List<DirectUsage> directUsage,
            SideUsageView priorUsage,
            List<ReturnChoice> returnable,
            CompletionLogView completion,
            List<FollowUpLink> links,
            List<QualityItem> quality,
            List<AcceptanceStep> acceptance,
            List<CompanyChoice> companies,
            List<SentRepair> outbound,
            List<RepairProgress> releases,
            List<RateVersion> rates,
            List<ActualCost> costs,
            List<WorkStep> history) {}

    private static final Set<String> CORE =
            Set.of(
                    "start",
                    "log",
                    "suspend",
                    "resume",
                    "feedback",
                    "complete",
                    "complete-temporary",
                    "accept",
                    "accept-fail",
                    "record-completion",
                    "record-side-materials",
                    "record-side-return");
    @org.springframework.beans.factory.annotation.Autowired private OutsideRepair repairs;
    private final WorkOrderService orders;
    private final RepairDesk desk;
    private final WorkSupply supply;
    private final WorkCosts costs;
    private final WorkQuality quality;
    private final WorkSignatures signatures;
    private final EquipmentOccurrenceApi installations;
    private final PermissionApi rights;
    private final DataScopeChecker access;
    private final ExecutionDirectory directory;
    private final ReportFiles attachments;
    private final CompletionRecords records;
    private final FileApi files;
    private final VerificationPhotoApi photos;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    ExecutionDesk(
            WorkOrderService orders,
            RepairDesk desk,
            WorkSupply supply,
            WorkCosts costs,
            WorkQuality quality,
            WorkSignatures signatures,
            EquipmentOccurrenceApi installations,
            PermissionApi rights,
            DataScopeChecker access,
            ExecutionDirectory directory,
            ReportFiles attachments,
            FileApi files,
            VerificationPhotoApi photos,
            CompletionRecords records,
            JdbcTemplate db,
            ObjectMapper json,
            Clock clock) {
        this.orders = orders;
        this.desk = desk;
        this.supply = supply;
        this.costs = costs;
        this.quality = quality;
        this.signatures = signatures;
        this.installations = installations;
        this.rights = rights;
        this.access = access;
        this.directory = directory;
        this.attachments = attachments;
        this.records = records;
        this.files = files;
        this.photos = photos;
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    private List<CompanyChoice> companies(State s) {
        return directory.repairChoices(s.id(), s.owner(), s.specialty());
    }

    private List<String> actions(State s, UserPrincipal u, boolean mobile) {
        if (!orders.writable(u, s)) return List.of();
        var result =
                new ArrayList<>(
                        orders.actions(u, s, mobile).stream().filter(CORE::contains).toList());
        if (!mobile && signatures.eligible(s, u.userId())) result.add("sign-accept");
        if ("IN_PROGRESS".equals(s.status()) && !mobile) {
            if (rights.has(u.userId(), "maint:rate:edit")) result.add("publish-rate");
            if (rights.has(u.userId(), "maint:wo:cost")) result.add("cost");
        }
        if (orders.worker(u, s) && Set.of("PREPARING", "IN_PROGRESS").contains(s.status())) {
            if ("PREPARING".equals(s.status())
                    && !Boolean.TRUE.equals(
                            db.queryForObject(
                                    """
                    select exists(select 1 from maint.wo_action where wo_id=? and action='arrive'
                      and version>(select max(version) from maint.wo_action where wo_id=? and action='take'))
                    """,
                                    Boolean.class,
                                    s.id(),
                                    s.id()))) result.add("arrive");
            result.addAll(List.of("prepare-parts", "issue"));
            var facts = supply.movements(s.id());
            if (facts.stream()
                    .anyMatch(
                            row -> "issue".equals(row.action()) && row.remaining().signum() > 0)) {
                result.addAll(List.of("handover", "return-stock"));
                if ("IN_PROGRESS".equals(s.status())) result.add("use");
            }
            if ("IN_PROGRESS".equals(s.status())) {
                if (facts.stream()
                        .anyMatch(
                                row -> "use".equals(row.action()) && row.remaining().signum() > 0))
                    result.addAll(List.of("reverse-use", "replace-part"));
                if (rights.has(u.userId(), "contractor:material:apply")
                        && rights.has(u.userId(), "contractor:material:view")
                        && !companies(s).isEmpty()
                        && repairs.available(s.id())) result.add("outsource");
                if (quality.items(s).stream().anyMatch(QualityItem::recordable)) result.add("qc");
            }
        }
        return List.copyOf(result);
    }

    private List<AcceptanceStep> acceptance(UUID id) {
        return db.query(
                """
                select a.round_no,l.level_no,l.snapshot->>'name',x.action,a.completion_id,
                   b.signature_id,x.proof->>'ratings',x.command->>'reason',x.acted_at
                from maint.wo_acceptance_round a join maint.wo_acceptance_level l on l.completion_id=a.completion_id
                left join maint.wo_acceptance_result b on b.completion_id=l.completion_id and b.level_no=l.level_no
                left join maint.wo_execution x on x.id=b.execution_id and x.wo_id=a.wo_id
                where a.wo_id=? order by a.round_no,l.level_no
                """,
                (r, n) ->
                        new AcceptanceStep(
                                r.getInt(1) + 1,
                                r.getInt(2),
                                r.getString(3),
                                r.getString(4),
                                r.getObject(5, UUID.class),
                                r.getObject(6, UUID.class),
                                r.getString(7) == null
                                        ? List.of()
                                        : Arrays.asList(
                                                json.readValue(r.getString(7), Integer[].class)),
                                r.getString(8),
                                r.getObject(9, OffsetDateTime.class)),
                id);
    }

    public ExecutionView view(boolean mobile, UUID id) {
        var u = desk.actor(mobile);
        var state = orders.load(id, false);
        var w = orders.get(id);
        var a = actions(state, u, mobile);
        var stock = supply.positions(u.userId());
        boolean cost = !mobile && rights.has(u.userId(), "maint:wo:cost");
        boolean rate = !mobile && rights.has(u.userId(), "maint:rate:edit");
        var outbound =
                db.query(
                        "select details::text from maint.wo_action where wo_id=? and action='outsource' order by version",
                        (r, n) -> json.readValue(r.getString(1), SentRepair.class),
                        id);
        String notice = a.contains("start") || a.contains("resume") ? null : w.blockedReason();
        if ("PENDING_ACCEPTANCE".equals(w.status()) && a.isEmpty())
            notice = "等待本轮属地反馈、验收资格或有效签认依据。";
        var result =
                new ExecutionView(
                        id,
                        w.docNo(),
                        state.version(),
                        state.status(),
                        state.device(),
                        state.hist(),
                        w.equipmentCode(),
                        w.tagNo(),
                        w.finishDueAt(),
                        notice,
                        a,
                        a.contains("suspend")
                                ? desk.options("WO_SUSPEND_REASON", state.specialty())
                                : List.of(),
                        rate ? desk.options("WO_TRADE", state.specialty()) : List.of(),
                        cost ? desk.options("WO_LABOR_COEF", state.specialty()) : List.of(),
                        stock,
                        supply.parts(state, u.userId(), stock),
                        List.of("仓储部库存未提供", "运维自有库未共享"),
                        supply.movements(id),
                        supply.direct(id),
                        a.contains("record-side-materials") ? orders.materials(id) : null,
                        a.contains("record-side-return") ? orders.returns(id) : List.of(),
                        a.contains("record-completion") ? orders.logs(id) : records.history(state),
                        orders.followUps(id),
                        quality.items(state),
                        acceptance(id),
                        a.contains("outsource") ? companies(state) : List.of(),
                        outbound,
                        repairs.progress(id),
                        cost || rate ? costs.rates() : List.of(),
                        cost ? costs.entries(id) : List.of(),
                        w.history());
        if (desk.actor(mobile) != u) throw absent();
        access.requireRead("WO", id);
        return result;
    }

    // 仅传命令正文摘要，瞬时身份凭据既不入操作表也不参与摘要。
    public DeskReceipt write(
            boolean mobile, UUID id, UUID key, String action, ExecutionInput in, String password) {
        var u = desk.actor(mobile);
        if (key == null
                || mobile && password != null
                || password != null && !"sign-accept".equals(action)) throw bad();
        var digest = desk.digest("execution", id, action, in);
        db.queryForList("select pg_advisory_xact_lock(hashtextextended(cast(? as text),3))", key);
        var s = orders.load(id, true);
        access.requireRead("WO", id);
        requireRole(action, s, u, mobile);
        var old =
                db.query(
                        """
                select wo_id,actor,device_id,digest,applied_version,received_at from maint.wo_request where request_id=?
                """,
                        (r, n) -> {
                            if (!id.equals(r.getObject(1, UUID.class))
                                    || !u.userId().equals(r.getObject(2, UUID.class))
                                    || !Objects.equals(u.deviceId(), r.getObject(3, UUID.class)))
                                throw absent();
                            if (!digest.equals(r.getString(4)) || r.getInt(5) > s.version())
                                throw stale();
                            return new DeskReceipt(
                                    id, r.getInt(5), r.getObject(6, OffsetDateTime.class), true);
                        },
                        key);
        if (!old.isEmpty()) return old.getFirst();
        if (s.version() != in.version()) throw stale();
        if (!actions(s, u, mobile).contains(action)) throw missing("该动作当前不可办理，请核对本轮原件与权限");
        var now = OffsetDateTime.now(clock);
        if (WorkSupply.OPERATIONS.contains(action)) supply.write(s, u, action, in, now);
        else apply(s, u, action, in, now, password);
        if (orders.load(id, true).version() != s.version() + 1) throw stale();
        db.update(
                """
                insert into maint.wo_request(request_id,actor,device_id,digest,wo_id,applied_version,received_at)
                values(?,?,?,?,?,?,?)
                """,
                key,
                u.userId(),
                u.deviceId(),
                digest,
                id,
                s.version() + 1,
                now);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    public void beforeCommit(boolean readOnly) {
                        if (desk.actor(mobile) != u) throw denied();
                        requireRole(action, s, u, mobile);
                        access.requireWrite("WO", id);
                        access.requireRead("WO", id);
                        access.requireRead("EQUIPMENT", s.device());
                        access.requireRead("ASSET_LOCATION", s.place());
                    }
                });
        return new DeskReceipt(id, s.version() + 1, now, false);
    }

    private void requireRole(String action, State s, UserPrincipal u, boolean mobile) {
        boolean allowed =
                switch (action) {
                    case "feedback" ->
                            rights.has(u.userId(), "maint:wo:territory")
                                    && orders.employed(u, s.owner());
                    case "sign-accept", "accept", "accept-fail" ->
                            !u.userId().equals(s.worker())
                                    && (!mobile || !"sign-accept".equals(action));
                    case "publish-rate" -> !mobile && rights.has(u.userId(), "maint:rate:edit");
                    case "cost" -> !mobile && rights.has(u.userId(), "maint:wo:cost");
                    default -> orders.worker(u, s);
                };
        if (!allowed) throw absent();
    }

    private void apply(
            State s,
            UserPrincipal u,
            String action,
            ExecutionInput in,
            OffsetDateTime now,
            String password) {
        var id = s.id();
        switch (action) {
            case "arrive" -> {
                var match =
                        installations
                                .find(s.device(), s.place(), now)
                                .orElseThrow(() -> missing("原实物已离位或当前安装未核实"));
                if (!s.hist().equals(match.installationId())
                        || blank(in.text())
                        || !(in.text().strip().equals(match.code())
                                || in.text().strip().equals(match.tagNo())))
                    throw missing("扫描结果与工单原实物或安装不符");
                orders.recordFact(
                        s,
                        u,
                        action,
                        Map.of("reason", in.text().strip(), "installation", s.hist()),
                        now);
            }
            case "cost" -> orders.recordFact(s, u, action, costs.calculate(in, now), now);
            case "publish-rate" ->
                    orders.recordFact(
                            s,
                            u,
                            action,
                            Map.of("rateId", costs.publish(u.userId(), in.rate(), now)),
                            now);
            case "qc" ->
                    orders.recordFact(
                            s, u, action, quality.record(s, in.original(), in.text()), now);
            case "outsource" -> {
                if (in.expectedBack() == null
                        || in.expectedBack().isBefore(now.toLocalDate())
                        || blank(in.text())
                        || blank(in.accessories())
                        || in.photoId() == null) throw bad();
                var company =
                        companies(s).stream()
                                .filter(c -> c.id().equals(in.companyId()))
                                .findFirst()
                                .orElseThrow(WorkOrderService::absent);
                attach(s, u, in.photoId(), in.photoHash());
                var fact =
                        new SentRepair(
                                company.id(),
                                company.name(),
                                in.text(),
                                in.accessories(),
                                in.expectedBack(),
                                in.photoId());
                var source = orders.recordFact(s, u, action, fact, now);
                repairs.create(s, source, u.userId(), fact, now);
            }
            case "record-completion" -> {
                if (in.completion() == null || in.completion().version() != s.version())
                    throw bad();
                attach(s, u, in.completion().photoId(), in.photoHash());
                orders.recordCompletion(id, in.completion());
            }
            case "record-side-materials" -> {
                if (in.usage() == null || in.usage().version() != s.version()) throw bad();
                orders.recordUsage(id, in.usage());
            }
            case "record-side-return" -> {
                if (in.returned() == null || in.returned().version() != s.version()) throw bad();
                orders.recordReturn(id, in.returned());
            }
            default -> {
                boolean temporary = "complete-temporary".equals(action);
                boolean finishing = temporary || "complete".equals(action);
                if (finishing != (in.repair() != null) || temporary && in.newFact() == null)
                    throw bad();
                var command =
                        new WorkCommand(
                                s.version(),
                                in.text(),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                in.repair());
                if ("sign-accept".equals(action))
                    signatures.sign(s, u.userId(), command, in.ratings(), password);
                orders.online(
                        id,
                        temporary ? "complete" : "sign-accept".equals(action) ? "accept" : action,
                        command,
                        temporary
                                ? new TemporaryCompletion(
                                        s.version(), in.repair(), in.newFact(), in.original())
                                : null);
            }
        }
    }

    private void attach(State s, UserPrincipal u, UUID id, String hash) {
        if (orders.logs(s.id()).photos().stream().anyMatch(p -> p.id().equals(id))) {
            if (u.deviceId() != null && hash != null) throw stale();
            return;
        }
        if (u.deviceId() != null
                ? hash == null || !photos.temporary(id, hash.toLowerCase(Locale.ROOT))
                : hash != null) throw absent();
        attachments.bindCompletion(u.userId(), s.id(), id);
        if (files.forDocument("WO", s.id()).stream()
                .noneMatch(
                        f ->
                                id.equals(f.id())
                                        && "PHOTO".equals(f.category())
                                        && f.mimeType() != null
                                        && f.mimeType().startsWith("image/"))) throw absent();
    }
}
