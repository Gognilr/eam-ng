package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.CheckItemStore.get;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.CheckRules;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Service
@NoDataScope(reason = "本人预览且限定标准编号与版本，资产 API 复查 ASSET_CLASS、EQUIPMENT 可读写集合后逐项核验")
public class StandardPropagation {
    private final InspectionAccess access;
    private final EquipmentSelectionApi selection;
    private final InspectionReceipts receipts;
    private final CheckCatalog catalog;
    private final CheckItemStore store;
    private final JdbcTemplate db;
    private final Ids ids;

    StandardPropagation(
            InspectionAccess access,
            EquipmentSelectionApi selection,
            InspectionReceipts receipts,
            CheckCatalog catalog,
            CheckItemStore store,
            JdbcTemplate db,
            Ids ids) {
        this.access = access;
        this.selection = selection;
        this.receipts = receipts;
        this.catalog = catalog;
        this.store = store;
        this.db = db;
        this.ids = ids;
    }

    private record Batch(
            CheckItem standard,
            List<AffectedEquipment> rows,
            List<CheckItem> updates,
            String binding) {}

    private Batch batch(StandardSelection s, boolean lock) {
        var c = access.classification(s.classId(), lock, false);
        access.checker.requireWrite(CLASS, c.id());
        var source = get(store.standards(c.id()), s.itemId());
        if (source.version() != s.version()) throw changed();
        if (lock && source.item().enabled()) access.classification(c.id(), true, true);
        var dictionary = catalog.validate(source.item(), lock);
        var machines = selection.writableInClass(c.id());
        var rows = new ArrayList<AffectedEquipment>();
        var updates = new ArrayList<CheckItem>();
        for (var e : machines) {
            if (lock && !e.equals(access.machine(e.id(), true))) throw changed();
            var local = CheckStandards.match(source, store.local(e.id()));
            var difference = CheckRules.compare(source, local);
            if (difference == Difference.CHANGED) updates.add(local);
            rows.add(
                    new AffectedEquipment(
                            e.id(),
                            e.equipCode(),
                            e.name(),
                            e.version(),
                            local == null ? null : local.id(),
                            local == null ? null : local.version(),
                            difference));
        }
        var grants =
                access.scope(EQUIP, true).grants().stream()
                        .map(
                                g ->
                                        new ScopeFilter(
                                                        access.actor().userId(),
                                                        EQUIP,
                                                        List.of(g),
                                                        Set.of())
                                                .scopeGrantsJson())
                        .sorted()
                        .toList();
        return new Batch(
                source, rows, updates, receipts.hash(c.version(), s, dictionary, grants, rows));
    }

    @Transactional
    public PropagationPreview preview(StandardSelection s) {
        var user = access.require(STD);
        var batch = batch(s, false);
        UUID id = ids.newId();
        written(
                db.update(
                        """
                        insert into inspection.propagation_preview(id,created_at,created_by,item_id,item_version,binding,affected)
                        values(?,?,?,?,?,?,?)
                        """,
                        id,
                        access.now(),
                        user.userId(),
                        s.itemId(),
                        s.version(),
                        batch.binding(),
                        batch.updates().size()));
        if (user != access.require(STD)) throw denied();
        return new PropagationPreview(id, batch.standard(), batch.updates().size(), batch.rows());
    }

    private record Preview(String binding, int affected, OffsetDateTime at, String result) {}

    @Transactional
    public PropagationResult propagate(PropagateRequest request) {
        var user = access.require(STD);
        var s = request.selected();
        var id = request.previewId();
        var preview =
                db
                        .query(
                                """
                                select binding,affected,applied_at,result_binding from inspection.propagation_preview
                                  where id=? and created_by=? and item_id=? and item_version=? for update
                                """,
                                (rs, n) ->
                                        new Preview(
                                                rs.getString(1),
                                                rs.getInt(2),
                                                rs.getObject(3, OffsetDateTime.class),
                                                rs.getString(4)),
                                id,
                                user.userId(),
                                s.itemId(),
                                s.version())
                        .stream()
                        .findFirst()
                        .orElseThrow(InspectionAccess::missing);
        var batch = batch(s, true);
        if (preview.at() != null) {
            if (!batch.binding().equals(preview.result())) throw changed();
            return new PropagationResult(id, preview.affected(), preview.at());
        }
        if (!preview.binding().equals(batch.binding())
                || preview.affected() != batch.updates().size()) throw changed();
        var now = access.now();
        for (var local : batch.updates()) {
            store.save(
                    false,
                    local.parentId(),
                    local,
                    batch.standard().item(),
                    batch.standard(),
                    user.userId(),
                    now);
            access.record(
                    "item.propagate",
                    EQUIP,
                    local.parentId(),
                    user,
                    Map.of(
                            "previewId",
                            id,
                            "before",
                            local,
                            "source",
                            batch.standard(),
                            "version",
                            local.version() + 1));
        }
        var after = batch(s, false);
        if (!after.updates().isEmpty() || after.rows().size() != batch.rows().size())
            throw changed();
        written(
                db.update(
                        "update inspection.propagation_preview set applied_at=?,result_binding=?"
                            + " where id=? and applied_at is null",
                        now,
                        after.binding(),
                        id));
        access.record(
                "standard.propagate",
                CLASS,
                s.classId(),
                user,
                Map.of("previewId", id, "selection", s, "updated", preview.affected()));
        access.guard(
                user,
                STD,
                () -> {
                    access.checker.requireWrite(CLASS, s.classId());
                    for (var e : batch.rows()) access.checker.requireWrite(EQUIP, e.equipmentId());
                });
        return new PropagationResult(id, preview.affected(), now);
    }
}
