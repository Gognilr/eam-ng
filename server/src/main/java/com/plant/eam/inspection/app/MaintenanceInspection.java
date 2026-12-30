package com.plant.eam.inspection.app;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.inspection.api.*;
import com.plant.eam.maint.api.*;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import com.plant.eam.schedule.api.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "按当前任职、动作权限、所属范围与实物逐条核验，后台仅处理已绑定来源")
public class MaintenanceInspection implements MaintenanceInspectionApi {
    private final JdbcTemplate db;
    private final DataScopeChecker access;

    public MaintenanceInspection(JdbcTemplate db, DataScopeChecker access) {
        this.db = db;
        this.access = access;
    }

    public boolean overlap(AnomalyModel.AnomalyRaised e) {
        var rows =
                db.queryForList(
                        """
            select a.id from inspection.anomaly a join inspection.anomaly_occurrence o on o.anomaly_id=a.id
            where a.id=? and o.id=? and a.equipment_id=? and a.check_item_id=?
              and a.point_code is not distinct from ? and o.level=? and o.source=? and o.found_at=? for share of a
            """,
                        UUID.class,
                        e.anomalyId(),
                        e.occurrenceId(),
                        e.equipmentId(),
                        e.checkItemId(),
                        e.pointCode(),
                        e.level().name(),
                        e.source(),
                        e.foundAt());
        if (rows.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        return repairRequested(e.anomalyId(), e.equipmentId());
    }

    public boolean repairRequested(UUID id, UUID equipment) {
        var rows =
                db.queryForList(
                        "select id from inspection.anomaly where id=? and equipment_id=? for share",
                        UUID.class,
                        id,
                        equipment);
        if (rows.isEmpty()) throw new BizException(CommonErrors.NOT_FOUND);
        return !db.queryForList(
                        """
            select id from inspection.anomaly_branch where anomaly_id=? and target_type='WO' and active
            """,
                        UUID.class,
                        id)
                .isEmpty();
    }

    public Tag point(UUID id, UUID owner) {
        access.requireRead("INSP_CHECKPOINT", id);
        return db
                .query(
                        """
            select version,name,location_id from inspection.checkpoint where id=? and owner_org_id=? and enabled
            and nfc_uid is not null for share
            """,
                        (q, n) -> {
                            access.requireRead("ASSET_LOCATION", q.getObject(3, UUID.class));
                            return new Tag(q.getInt(1), q.getString(2));
                        },
                        id,
                        owner)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(CommonErrors.NOT_FOUND));
    }

    public boolean verify(UUID id, int version, UUID owner, String nfc, OffsetDateTime at) {
        return point(id, owner).version() == version
                && !db.queryForList(
                                """
            select id from inspection.checkpoint where id=? and version=? and upper(nfc_uid)=upper(?)
            and nfc_bound_at<=? and enabled for share
            """,
                                UUID.class,
                                id,
                                version,
                                nfc,
                                at)
                        .isEmpty();
    }
}
