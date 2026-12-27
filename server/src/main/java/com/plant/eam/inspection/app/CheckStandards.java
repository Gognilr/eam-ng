package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.CheckItemStore.get;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;
import com.plant.eam.inspection.domain.CheckRules;

import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class CheckStandards {
    private final InspectionAccess access;
    private final InspectionReceipts receipts;
    private final CheckCatalog catalog;
    private final CheckItemStore store;

    CheckStandards(
            InspectionAccess access,
            InspectionReceipts receipts,
            CheckCatalog catalog,
            CheckItemStore store) {
        this.access = access;
        this.receipts = receipts;
        this.catalog = catalog;
        this.store = store;
    }

    public CheckOptions options() {
        access.require(STD);
        return catalog.options();
    }

    public PageResult<EquipmentChoice> equipment(int page, int size, boolean route) {
        var p = access.require(route ? ROUTES : STD);
        var data = access.equipment.list(page, size);
        if (access.require(route ? ROUTES : STD) != p) throw denied();
        return new PageResult<>(
                data.items().stream().map(InspectionAccess::choice).toList(),
                data.total(),
                page,
                size);
    }

    public List<CheckItem> list(UUID parent, boolean standard) {
        var user = access.require(STD);
        var before = parent(parent, standard, false, false);
        var result = standard ? store.standards(parent) : store.local(parent);
        if (!before.equals(parent(parent, standard, false, false)) || user != access.require(STD))
            throw missing();
        return result;
    }

    Object parent(UUID parent, boolean standard, boolean lock, boolean enabled) {
        return standard
                ? access.classification(parent, lock, enabled)
                : access.machine(parent, lock);
    }

    public ItemComparison differences(UUID id) {
        access.require(STD);
        var machine = access.machine(id, false);
        var defaults = list(machine.classId(), true);
        var locals = list(id, false);
        var out = new ArrayList<ItemDifference>();
        var seen = new HashSet<UUID>();
        for (var s : defaults) {
            var e = match(s, locals);
            if (e != null) seen.add(e.id());
            out.add(new ItemDifference(s, e, CheckRules.compare(s, e)));
        }
        for (var e : locals)
            if (!seen.contains(e.id()))
                out.add(new ItemDifference(null, e, CheckRules.compare(null, e)));
        if (!machine.equals(access.machine(id, false))) throw changed();
        return new ItemComparison(id, machine.classId(), machine.useStatus(), out);
    }

    static CheckItem match(CheckItem standard, List<CheckItem> locals) {
        return locals.stream()
                .filter(i -> standard.id().equals(i.sourceStdItemId()))
                .findFirst()
                .orElseGet(
                        () ->
                                locals.stream()
                                        .filter(i -> standard.item().code().equals(i.item().code()))
                                        .findFirst()
                                        .orElse(null));
    }

    @Transactional
    public CheckItem save(UUID parent, boolean standard, UUID id, CheckWrite request, UUID key) {
        version(id, request.version());
        var user = access.require(STD);
        var receipt =
                receipts.request(
                        key, user, standard ? "standard" : "equipment", parent, id, request);
        var current = parent(parent, standard, true, request.item().enabled());
        var list = standard ? store.standards(parent) : store.local(parent);
        if (receipt.replay() != null) {
            var original = get(list, receipt.replay().id());
            if (original.version() != receipt.replay().version()) throw changed();
            return original;
        }
        var old = id == null ? null : get(list, id);
        if (old != null && old.version() != request.version()) throw changed();
        catalog.validate(request.item(), true);
        var now = access.now();
        var saved = store.save(standard, parent, old, request.item(), null, user.userId(), now);
        var result = get(standard ? store.standards(parent) : store.local(parent), saved);
        receipts.finish(receipt, saved, result.version(), now);
        access.record(
                standard ? "standard.save" : "item.save",
                standard ? CLASS : EQUIP,
                parent,
                user,
                old == null ? Map.of("after", result) : Map.of("before", old, "after", result));
        access.guard(
                user,
                STD,
                () -> {
                    access.checker.requireWrite(standard ? CLASS : EQUIP, parent);
                    if (!current.equals(parent(parent, standard, false, false))) throw changed();
                });
        return result;
    }

    public ApplicableItems applicable(UUID id, Layer layer) {
        access.require(STD);
        var e = access.machine(id, false);
        var result = applicable(e, layer);
        if (!e.equals(access.machine(id, false))) throw changed();
        return new ApplicableItems(
                choice(e), layer, "UNDER_REPAIR".equals(e.useStatus()) ? "检修中" : null, result);
    }

    /** 后续生成和现场确认共用同一状态筛选，调用者持有当前实物引用。 */
    List<CheckItem> applicable(EquipmentRef equipment, Layer layer) {
        return store.local(equipment.id()).stream()
                .filter(
                        i ->
                                i.item().layer() == layer
                                        && CheckRules.applies(
                                                i.item().enabled(),
                                                i.item().applicableStates(),
                                                equipment.useStatus()))
                .toList();
    }
}
