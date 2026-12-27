package com.plant.eam.inspection.app;

import static com.plant.eam.inspection.api.InspectionModel.*;
import static com.plant.eam.inspection.app.InspectionAccess.*;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.security.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.*;

import java.time.*;
import java.util.*;

@Component
@NoDataScope(reason = "Q-545：仅在提交后消费建档事件，资产方锁定并核实设备、子类、创建时间；无用户查询入口")
public class EquipmentInheritance {
    private final JdbcTemplate db;
    private final AssetReferenceLockApi assets;
    private final CheckItemStore items;
    private final InspectionAccess access;

    EquipmentInheritance(
            JdbcTemplate db,
            AssetReferenceLockApi assets,
            CheckItemStore items,
            InspectionAccess access) {
        this.db = db;
        this.assets = assets;
        this.items = items;
        this.access = access;
    }

    @ApplicationModuleListener
    public void created(EquipmentCreated event) {
        if (event == null
                || event.equipmentId() == null
                || event.classId() == null
                || event.createdAt() == null
                || !assets.lockCreation(event)) return;
        var id = event.equipmentId();
        var now = access.now();
        if (db.update(
                        """
                        insert into inspection.creation_receipt(equipment_id,class_id,event_at,consumed_at)
                        values(?,?,?,?) on conflict(equipment_id) do nothing
                        """,
                        id,
                        event.classId(),
                        event.createdAt(),
                        now)
                == 0) return;
        var reserved = new HashSet<String>();
        for (var local : items.local(id)) reserved.add(local.item().code());
        var copied = new LinkedHashMap<UUID, Integer>();
        for (var standard : items.standards(event.classId())) {
            if (!standard.item().enabled() || !reserved.add(standard.item().code())) continue;
            items.save(false, id, null, standard.item(), standard, null, now);
            copied.put(standard.id(), standard.version());
        }
        if (!copied.isEmpty())
            access.record(
                    "item.inherit",
                    EQUIP,
                    id,
                    null,
                    Map.of("eventAt", event.createdAt(), "sourceVersions", copied));
    }
}
