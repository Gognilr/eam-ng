package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.maint.spi.WorkEvidence.*;
import com.plant.eam.maint.spi.WorkFactSource;
import com.plant.eam.spare.api.SideStockApi;
import com.plant.eam.spare.api.SideStockChoices;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;

/** Q-657 只记录有来源的实际装用。库存与领退账仍归 B02。 */
@Component
public class SideMaterialRecords {
    public record UsedSideItem(
            UUID lineId,
            @NotNull UUID storeId,
            @NotNull UUID itemId,
            @NotBlank @Size(max = 120) String part,
            @NotNull @Positive @Digits(integer = 10, fraction = 4) BigDecimal quantity) {}

    public record SideUsageLog(
            @NotNull @PositiveOrZero Integer version,
            @NotEmpty List<@NotNull @Valid UsedSideItem> lines) {}

    public record SideUsageView(
            UUID id,
            List<UsedSideItem> lines,
            Set<UUID> posted,
            List<SideStockChoices.SideChoice> choices) {}

    private record Sheet(UUID id, Instant createdAt) {}

    private record Entry(UsedSideItem line, UUID change, String name, String unit) {
        Material material() {
            return new Material(
                    change, line.lineId(), line.storeId(), line.itemId(), line.quantity(), null);
        }
    }

    private final JdbcTemplate db;
    private final CompletionRecords rounds;
    private final SideStockApi stock;
    private final SideStockChoices choices;
    private final ObjectMapper json;
    private final PermissionApi permissions;

    SideMaterialRecords(
            JdbcTemplate db,
            CompletionRecords rounds,
            SideStockApi stock,
            SideStockChoices choices,
            ObjectMapper json,
            PermissionApi permissions) {
        this.db = db;
        this.rounds = rounds;
        this.stock = stock;
        this.choices = choices;
        this.json = json;
        this.permissions = permissions;
    }

    boolean enabled(UUID actor) {
        return permissions.has(actor, "spare:side:view")
                && permissions.has(actor, "spare:side:manage");
    }

    private List<Entry> entries(UUID order, UUID sheet) {
        return db.query(
                """
            select l.id,l.store_id,l.item_id,l.part,l.qty,l.change_id,l.item_name,l.unit
            from maint.wo_side_line l join maint.wo_side_entry e on e.line_id=l.id and e.wo_id=l.wo_id
            where e.wo_id=? and e.usage_id=? order by l.item_id,l.id
            """,
                (rs, n) ->
                        new Entry(
                                new UsedSideItem(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getString(4),
                                        rs.getBigDecimal(5)),
                                rs.getObject(6, UUID.class),
                                rs.getString(7),
                                rs.getString(8)),
                order,
                sheet);
    }

    private Optional<Sheet> current(UUID order, UUID equipment, UUID actor, int version) {
        return db
                .query(
                        """
            select u.id,u.created_at from maint.wo_side_usage u join maint.wo_action a
             on a.wo_id=u.wo_id and a.version=u.wo_version and a.actor=u.created_by and a.action='record-side-materials'
            where u.wo_id=? and u.equipment_id=? and u.created_by=? and u.round_id=? and u.wo_version<=?
            order by u.wo_version desc limit 1
            """,
                        (rs, n) ->
                                new Sheet(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, OffsetDateTime.class).toInstant()),
                        order,
                        equipment,
                        actor,
                        rounds.round(order, version),
                        version)
                .stream()
                .findFirst();
    }

    private record Prior(String proof, int version) {}

    private List<Material> withReturns(UUID order, int version, List<Entry> lines) {
        var result = new ArrayList<>(lines.stream().map(Entry::material).toList());
        result.addAll(
                db.query(
                        """
 select r.id,l.id,l.store_id,l.item_id,r.qty,r.original_txn_id from maint.wo_side_return r
 join maint.wo_side_line l on l.wo_id=r.wo_id and l.id=r.line_id
 where r.wo_id=? and r.wo_version<=? order by r.wo_version
 """,
                        (rs, n) ->
                                new Material(
                                        rs.getObject(1, UUID.class),
                                        rs.getObject(2, UUID.class),
                                        rs.getObject(3, UUID.class),
                                        rs.getObject(4, UUID.class),
                                        rs.getBigDecimal(5),
                                        rs.getObject(6, UUID.class)),
                        order,
                        version));
        return result;
    }

    private Map<UUID, Entry> posted(UUID order) {
        var prior =
                db.query(
                        "select proof::text,version from maint.wo_execution where wo_id=? and action='complete' order by version desc limit 1",
                        (rs, n) -> new Prior(rs.getString(1), rs.getInt(2)),
                        order);
        if (prior.isEmpty()) return Map.of();
        var proof = json.readValue(prior.getFirst().proof(), Proof.class);
        var ref = proof.sources().get("MATERIALS");
        if (ref == null || proof.materials() == null) throw missing("原轮实耗依据");
        var saved = entries(order, ref.id());
        if (saved.isEmpty()
                && proof.materials().isEmpty()
                && issued(order, prior.getFirst().version())
                        .filter(refId -> refId.id().equals(ref.id()))
                        .isPresent()) return Map.of();
        if (saved.isEmpty()
                || !withReturns(order, prior.getFirst().version(), saved).equals(proof.materials()))
            throw missing("原轮机旁用料明细");
        Map<UUID, Entry> result = new HashMap<>();
        for (var e : saved) result.put(e.line.lineId(), e);
        return result;
    }

    private void verify(Entry entry) {
        var balance = stock.read(entry.line.storeId(), entry.line.itemId());
        if (!balance.unit().equals(entry.unit) || !balance.name().equals(entry.name)) throw stale();
    }

    SideUsageView view(State r) {
        var retained = posted(r.id());
        var sheet = current(r.id(), r.device(), r.worker(), r.version());
        var rows =
                sheet.isPresent()
                        ? entries(r.id(), sheet.get().id())
                        : new ArrayList<>(retained.values());
        rows.forEach(this::verify);
        return new SideUsageView(
                sheet.map(Sheet::id).orElse(null),
                rows.stream().map(Entry::line).toList(),
                retained.keySet(),
                choices.choices());
    }

    void save(State r, UUID actor, SideUsageLog input, OffsetDateTime now) {
        var old = new HashMap<>(posted(r.id()));
        var draft = new HashMap<UUID, Entry>();
        current(r.id(), r.device(), actor, r.version())
                .ifPresent(
                        sheet -> {
                            for (var e : entries(r.id(), sheet.id())) {
                                if (!old.containsKey(e.line().lineId()))
                                    draft.put(e.line().lineId(), e);
                            }
                        });
        var sheet =
                db.queryForObject(
                        """
            insert into maint.wo_side_usage(created_at,created_by,updated_at,updated_by,wo_id,wo_version,equipment_id,round_id)
            values(?,?,?,?,?,?,?,?) returning id
            """,
                        UUID.class,
                        now,
                        actor,
                        now,
                        actor,
                        r.id(),
                        r.version() + 1,
                        r.device(),
                        rounds.round(r.id(), r.version()));
        for (var line :
                input.lines().stream()
                        .sorted(Comparator.comparing(UsedSideItem::itemId))
                        .toList()) {
            UUID id = line.lineId();
            if (id == null) {
                var item = stock.read(line.storeId(), line.itemId());
                id =
                        db.queryForObject(
                                """
                    insert into maint.wo_side_line(created_at,created_by,updated_at,updated_by,wo_id,store_id,item_id,item_name,unit,qty,part)
                    values(?,?,?,?,?,?,?,?,?,?,?) returning id
                    """,
                                UUID.class,
                                now,
                                actor,
                                now,
                                actor,
                                r.id(),
                                line.storeId(),
                                line.itemId(),
                                item.name(),
                                item.unit(),
                                line.quantity(),
                                line.part().strip());
            } else {
                var original = old.remove(id);
                if (original == null) original = draft.remove(id);
                if (original == null
                        || !original.line.storeId().equals(line.storeId())
                        || !original.line.itemId().equals(line.itemId())
                        || !original.line.part().equals(line.part())
                        || original.line.quantity().compareTo(line.quantity()) != 0) throw stale();
                verify(original);
            }
            db.update(
                    "insert into maint.wo_side_entry(usage_id,line_id,wo_id) values(?,?,?)",
                    sheet,
                    id,
                    r.id());
        }
        if (!old.isEmpty()) throw missing("请保留已记账的原用料行");
    }

    public record SideReturnLog(
            @NotNull @PositiveOrZero Integer version,
            @NotNull UUID lineId,
            @NotNull @Positive @Digits(integer = 10, fraction = 4) BigDecimal quantity,
            @NotBlank @Size(max = 500) String reason) {}

    public record ReturnChoice(
            UUID lineId,
            String name,
            String unit,
            String part,
            BigDecimal quantity,
            BigDecimal remaining) {}

    boolean canReturn(State r) {
        return current(r.id(), r.device(), r.worker(), r.version()).isPresent()
                && Boolean.TRUE.equals(
                        db.queryForObject(
                                "select exists(select 1 from maint.wo_side_posting where wo_id=?)",
                                Boolean.class,
                                r.id()));
    }

    List<ReturnChoice> returnable(State r) {
        var eligible = posted(r.id());
        var result =
                db.query(
                        """
          select l.id,l.item_name,l.unit,l.part,l.qty,l.qty-coalesce((select sum(b.qty) from maint.wo_side_return b where b.wo_id=l.wo_id and b.line_id=l.id),0)
          from maint.wo_side_posting p join maint.wo_side_line l on p.wo_id=l.wo_id and p.line_id=l.id
          where p.wo_id=? order by l.item_id,l.id
          """,
                        (rs, n) ->
                                new ReturnChoice(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getString(3),
                                        rs.getString(4),
                                        rs.getBigDecimal(5),
                                        rs.getBigDecimal(6)),
                        r.id());
        for (var row : result) {
            var original = eligible.get(row.lineId());
            if (original == null) throw stale();
            verify(original);
        }
        return result;
    }

    void saveReturn(State r, UUID user, SideReturnLog input, OffsetDateTime now) {
        var row =
                returnable(r).stream()
                        .filter(x -> x.lineId().equals(input.lineId()))
                        .findFirst()
                        .orElseThrow(WorkOrderService::stale);
        if (input.quantity().compareTo(row.remaining()) > 0) throw missing("超出本行可退数量");
        if (db.update(
                        """
         insert into maint.wo_side_return(created_at,created_by,updated_at,updated_by,wo_id,wo_version,line_id,original_txn_id,qty,reason)
         select ?,?,?,?,wo_id,?,line_id,txn_id,?,? from maint.wo_side_posting where wo_id=? and line_id=?
         """,
                        now,
                        user,
                        now,
                        user,
                        r.version() + 1,
                        input.quantity(),
                        input.reason().strip(),
                        r.id(),
                        input.lineId())
                != 1) throw stale();
    }

    // 先领后装用已按实领入账，留用料动作号，不再生成第二笔完工出库。
    private Optional<Reference> issued(UUID order, int version) {
        return db
                .query(
                        """
                select a.id,a.acted_at from maint.wo_action a where a.wo_id=? and a.version<=?
                and a.action in ('use','reverse-use','return-stock','replace-part')
                and exists(select 1 from maint.wo_action u where u.wo_id=a.wo_id and u.action='use' and u.version<=a.version)
                order by a.version desc limit 1
                """,
                        (r, n) ->
                                new Reference(
                                        r.getObject(1, UUID.class),
                                        r.getObject(2, OffsetDateTime.class).toInstant(),
                                        Instant.MAX),
                        order,
                        version)
                .stream()
                .findFirst();
    }

    Optional<WorkFactSource.Fact> source(Check c) {
        var sheetNow = current(c.order(), c.equipment(), c.actor(), c.version());
        if (sheetNow.isEmpty()) {
            if (Boolean.TRUE.equals(
                    db.queryForObject(
                            "select exists(select 1 from maint.wo_side_posting where wo_id=?)",
                            Boolean.class,
                            c.order()))) return Optional.empty();
            return issued(c.order(), c.version())
                    .map(
                            ref ->
                                    new WorkFactSource.Fact(
                                            WorkFactSource.Kind.MATERIALS,
                                            c,
                                            ref,
                                            new WorkFactSource.Consumption(List.of())));
        }
        if (!enabled(c.actor())) return Optional.empty();
        return sheetNow.flatMap(
                sheet -> {
                    var lines = entries(c.order(), sheet.id());
                    if (lines.isEmpty()) return Optional.empty();
                    lines.forEach(this::verify);
                    return Optional.of(
                            new WorkFactSource.Fact(
                                    WorkFactSource.Kind.MATERIALS,
                                    c,
                                    new Reference(sheet.id(), sheet.createdAt(), Instant.MAX),
                                    new WorkFactSource.Consumption(
                                            withReturns(c.order(), c.version(), lines))));
                });
    }
}

@Component
class MaterialSource implements WorkFactSource {
    private final CompletionRecordSource binding;
    private final SideMaterialRecords usage;

    MaterialSource(CompletionRecordSource binding, SideMaterialRecords usage) {
        this.binding = binding;
        this.usage = usage;
    }

    public Set<Kind> supports() {
        return Set.of(Kind.MATERIALS);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Fact> read(Kind kind, Check check) {
        if (kind != Kind.MATERIALS || !binding.bound(check)) return Optional.empty();
        return usage.source(check);
    }
}
