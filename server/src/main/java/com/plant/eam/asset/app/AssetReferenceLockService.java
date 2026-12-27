package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.util.*;

@Service
@Transactional(propagation = Propagation.MANDATORY)
@NoDataScope(reason = "先后两次经原主数据 API 校验查看权限和范围。后台只核建档事件三元组，不返回档案")
class AssetReferenceLockService implements AssetReferenceLockApi {
    private final JdbcTemplate db;
    private final ClassificationApi classes;
    private final EquipmentApi equipment;
    private final LocationApi locations;

    AssetReferenceLockService(
            JdbcTemplate db,
            ClassificationApi classes,
            EquipmentApi equipment,
            LocationApi locations) {
        this.db = db;
        this.classes = classes;
        this.equipment = equipment;
        this.locations = locations;
    }

    public ClassificationRef lockClass(UUID id, boolean enabled) {
        var chain = ClassificationAvailability.lock(db, classes, id);
        if (enabled) ClassificationAvailability.requireEnabled(db, id, true);
        return chain.getLast();
    }

    public EquipmentRef lockEquipment(UUID id) {
        var before = equipment.get(id);
        db.queryForObject("select id from asset.equipment where id=? for update", UUID.class, id);
        var now = equipment.get(id);
        if (!before.equals(now)) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return now;
    }

    public LocationRef lockLocation(UUID id) {
        var before = locations.get(id);
        db.queryForObject("select id from asset.location where id=? for share", UUID.class, id);
        var now = locations.get(id);
        if (!before.equals(now)) throw new BizException(CommonErrors.VERSION_CONFLICT);
        return now;
    }

    public boolean lockCreation(EquipmentCreated event) {
        return db.queryForList(
                                """
                                select id from asset.equipment where id=? and class_id=? and created_at=? for update
                                """,
                                UUID.class,
                                event.equipmentId(),
                                event.classId(),
                                event.createdAt())
                        .size()
                == 1;
    }
}
