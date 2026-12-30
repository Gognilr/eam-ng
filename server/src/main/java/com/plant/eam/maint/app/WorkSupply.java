package com.plant.eam.maint.app;

import static com.plant.eam.maint.app.WorkOrderService.*;

import com.plant.eam.asset.api.EquipmentBomApi;
import com.plant.eam.authz.api.PermissionApi;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.maint.app.ExecutionDesk.ExecutionInput;
import com.plant.eam.spare.api.*;
import com.plant.eam.spare.api.SideAvailabilityApi.StockPosition;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class WorkSupply {
    public record FitPart(
            UUID id,
            String code,
            String name,
            String unit,
            BigDecimal required,
            List<UUID> matchingItems) {}

    public record SupplyFact(
            String source,
            UUID storeId,
            UUID itemId,
            String name,
            String unit,
            BigDecimal quantity,
            String reference,
            UUID original,
            String text,
            UUID installationId) {}

    public record Movement(
            UUID id,
            String action,
            OffsetDateTime at,
            SupplyFact fact,
            BigDecimal remaining,
            BigDecimal net,
            UUID transaction) {}

    public record DirectUsage(
            UUID lineId,
            String name,
            String unit,
            String part,
            BigDecimal issued,
            BigDecimal returned,
            BigDecimal net,
            UUID transaction) {}

    static final Set<String> OPERATIONS =
            Set.of(
                    "prepare-parts",
                    "issue",
                    "handover",
                    "use",
                    "reverse-use",
                    "return-stock",
                    "replace-part");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SideStockApi stock;
    private final SideAvailabilityApi availability;
    private final EquipmentBomApi bom;
    private final PermissionApi rights;
    private final WorkOrderService orders;
    private final com.plant.eam.asset.api.EquipmentBusinessWriteApi assets;

    WorkSupply(
            JdbcTemplate db,
            ObjectMapper json,
            SideStockApi stock,
            SideAvailabilityApi availability,
            EquipmentBomApi bom,
            PermissionApi rights,
            WorkOrderService orders,
            com.plant.eam.asset.api.EquipmentBusinessWriteApi assets) {
        this.assets = assets;
        this.db = db;
        this.json = json;
        this.stock = stock;
        this.availability = availability;
        this.bom = bom;
        this.rights = rights;
        this.orders = orders;
    }

    List<StockPosition> positions(UUID actor) {
        return rights.has(actor, "spare:side:view") ? availability.positions() : List.of();
    }

    List<FitPart> parts(State state, UUID actor, List<StockPosition> stock) {
        if (!rights.has(actor, "asset:bom:edit")) return List.of();
        var result = new ArrayList<FitPart>();
        for (int page = 1; ; page++) {
            var batch = bom.equipment(state.device(), page, 100);
            for (var b : batch.items()) {
                if (!state.device().equals(b.equipmentId())) continue;
                var matches =
                        stock.stream()
                                .filter(
                                        i ->
                                                !blank(i.code())
                                                        && i.code().equals(b.u8InvCode())
                                                        && i.unit().equals(b.unit()))
                                .map(StockPosition::itemId)
                                .toList();
                result.add(
                        new FitPart(
                                b.id(), b.u8InvCode(), b.partName(), b.unit(), b.qty(), matches));
            }
            if (batch.items().isEmpty() || (long) page * batch.size() >= batch.total()) break;
        }
        return result;
    }

    List<DirectUsage> direct(UUID order) {
        return db.query(
                """
                select l.id,l.item_name,l.unit,l.part,l.qty,coalesce(sum(b.qty),0),p.txn_id
                from maint.wo_side_posting p join maint.wo_side_line l on l.id=p.line_id and l.wo_id=p.wo_id
                left join maint.wo_side_return b on b.line_id=l.id and b.wo_id=l.wo_id
                where p.wo_id=? group by l.id,p.txn_id order by l.id
                """,
                (r, n) ->
                        new DirectUsage(
                                r.getObject(1, UUID.class),
                                r.getString(2),
                                r.getString(3),
                                r.getString(4),
                                r.getBigDecimal(5),
                                r.getBigDecimal(6),
                                r.getBigDecimal(5).subtract(r.getBigDecimal(6)),
                                r.getObject(7, UUID.class)),
                order);
    }

    List<Movement> movements(UUID order) {
        var rows =
                db.query(
                        """
                select a.id,a.action,a.acted_at,a.details::text,i.txn_id from maint.wo_action a
                left join maint.wo_issue_ref i on i.action_id=a.id
                where a.wo_id=? and a.action in ('prepare-parts','issue','handover','use','reverse-use','return-stock','replace-part')
                order by a.version
                """,
                        (r, n) ->
                                new Movement(
                                        r.getObject(1, UUID.class),
                                        r.getString(2),
                                        r.getObject(3, OffsetDateTime.class),
                                        json.readValue(r.getString(4), SupplyFact.class),
                                        null,
                                        null,
                                        r.getObject(5, UUID.class)),
                        order);
        Map<UUID, BigDecimal> used = new HashMap<>(),
                back = new HashMap<>(),
                reversed = new HashMap<>(),
                replaced = new HashMap<>();
        Map<UUID, UUID> parent = new HashMap<>();
        for (var row : rows) {
            var f = row.fact();
            switch (row.action()) {
                case "use" -> {
                    parent.put(row.id(), f.original());
                    used.merge(f.original(), f.quantity(), BigDecimal::add);
                }
                case "reverse-use" -> {
                    reversed.merge(f.original(), f.quantity(), BigDecimal::add);
                    used.merge(parent.get(f.original()), f.quantity().negate(), BigDecimal::add);
                }
                case "return-stock" -> back.merge(f.original(), f.quantity(), BigDecimal::add);
                case "replace-part" -> replaced.merge(f.original(), f.quantity(), BigDecimal::add);
                default -> {}
            }
        }
        return rows.stream()
                .map(
                        row -> {
                            var id = row.id();
                            var qty = row.fact().quantity();
                            BigDecimal net = null, remaining = null;
                            if ("use".equals(row.action())) {
                                net = qty.subtract(reversed.getOrDefault(id, BigDecimal.ZERO));
                                remaining =
                                        net.subtract(replaced.getOrDefault(id, BigDecimal.ZERO));
                            } else if ("issue".equals(row.action())) {
                                net = used.getOrDefault(id, BigDecimal.ZERO);
                                remaining =
                                        qty.subtract(net)
                                                .subtract(back.getOrDefault(id, BigDecimal.ZERO));
                            }
                            return new Movement(
                                    id,
                                    row.action(),
                                    row.at(),
                                    row.fact(),
                                    remaining,
                                    net,
                                    row.transaction());
                        })
                .toList();
    }

    static tools.jackson.databind.JsonNode replacement(
            ObjectMapper json, UUID id, SupplyFact fact, OffsetDateTime now) {
        return json.valueToTree(
                Map.of(
                        "eventType",
                        "PART_REPLACE",
                        "occurredAt",
                        now.toInstant().toString(),
                        "title",
                        "维修换件",
                        "description",
                        fact.text(),
                        "attrs",
                        Map.of(
                                "change",
                                id,
                                "installationId",
                                fact.installationId(),
                                "use",
                                fact.original(),
                                "quantity",
                                fact.quantity(),
                                "part",
                                fact.name(),
                                "unit",
                                fact.unit())));
    }

    void write(
            State state,
            UserPrincipal actor,
            String action,
            ExecutionInput input,
            OffsetDateTime now) {
        var qty = input.quantity();
        if (qty == null || qty.signum() <= 0) throw bad();
        var history = movements(state.id());
        SupplyFact fact;
        UUID transaction = null;
        if (Set.of("issue", "prepare-parts").contains(action)) {
            if (input.original() != null || input.source() == null) throw bad();
            if ("SIDE".equals(input.source())) {
                var item =
                        positions(actor.userId()).stream()
                                .filter(
                                        i ->
                                                i.itemId().equals(input.itemId())
                                                        && i.storeId().equals(input.storeId()))
                                .findFirst()
                                .orElseThrow(WorkOrderService::absent);
                fact =
                        new SupplyFact(
                                "SIDE",
                                item.storeId(),
                                item.itemId(),
                                item.name(),
                                item.unit(),
                                qty,
                                item.code(),
                                null,
                                input.text(),
                                state.hist());
            } else {
                if (!Set.of("SERVICE", "WAREHOUSE").contains(input.source())
                        || blank(input.name())
                        || blank(input.unit())
                        || input.itemId() != null
                        || input.storeId() != null
                        || "issue".equals(action) && blank(input.reference())) throw bad();
                String ref = blank(input.reference()) ? null : input.reference().strip();
                if ("issue".equals(action)
                        && history.stream()
                                .anyMatch(
                                        h ->
                                                "issue".equals(h.action())
                                                        && h.fact().source().equals(input.source())
                                                        && ref.equals(h.fact().reference())))
                    throw stale();
                fact =
                        new SupplyFact(
                                input.source(),
                                null,
                                null,
                                input.name().strip(),
                                input.unit().strip(),
                                qty,
                                ref,
                                null,
                                input.text(),
                                state.hist());
            }
        } else {
            boolean fromUse = Set.of("reverse-use", "replace-part").contains(action);
            var origin =
                    history.stream()
                            .filter(
                                    h ->
                                            h.id().equals(input.original())
                                                    && (fromUse ? "use" : "issue")
                                                            .equals(h.action()))
                            .findFirst()
                            .orElseThrow(WorkOrderService::absent);
            if (blank(input.text()) || qty.compareTo(origin.remaining()) > 0)
                throw missing("原行可用数量和本次依据");
            var old = origin.fact();
            transaction = origin.transaction();
            if (!state.hist().equals(old.installationId())) throw stale();
            if ("SIDE".equals(old.source())) {
                if (!rights.has(actor.userId(), "spare:side:manage")) throw absent();
                var item = stock.read(old.storeId(), old.itemId());
                if (!old.unit().equals(item.unit()) || !old.name().equals(item.name()))
                    throw stale();
                if ("return-stock".equals(action) && transaction == null) throw stale();
            }
            fact =
                    new SupplyFact(
                            old.source(),
                            old.storeId(),
                            old.itemId(),
                            old.name(),
                            old.unit(),
                            qty,
                            old.reference(),
                            origin.id(),
                            input.text().strip(),
                            state.hist());
        }
        UUID id = orders.recordFact(state, actor, action, fact, now);
        if ("replace-part".equals(action)) {
            assets.recordEvent(
                    new com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request(
                            "WO",
                            state.id(),
                            id,
                            state.device(),
                            com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.WriteKind.EVENT,
                            replacement(
                                    json,
                                    id,
                                    fact,
                                    db.queryForObject(
                                            "select acted_at from maint.wo_action where id=?",
                                            OffsetDateTime.class,
                                            id))));
        }
        if ("SIDE".equals(fact.source()) && Set.of("issue", "return-stock").contains(action)) {
            var no =
                    db.queryForObject(
                            "select doc_no from maint.work_order where id=?",
                            String.class,
                            state.id());
            UUID txn =
                    stock.post(
                            state.id(),
                            no,
                            new SideStockApi.Change(
                                    id,
                                    transaction == null ? id : fact.original(),
                                    fact.storeId(),
                                    fact.itemId(),
                                    qty,
                                    transaction));
            db.update("insert into maint.wo_issue_ref(action_id,txn_id) values(?,?)", id, txn);
        }
    }
}
