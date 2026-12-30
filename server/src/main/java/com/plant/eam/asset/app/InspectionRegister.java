package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.asset.spi.EquipmentUsageGuard;
import com.plant.eam.authz.api.DataScopeChecker;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.NoDataScope;
import com.plant.eam.iam.api.CurrentUserApi;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
@NoDataScope(reason = "复用登记读取、设备写权限及合规任务写范围，使用限制合并各专业来源")
class InspectionRegister implements InspectionRegisterApi {
    private final JdbcTemplate db;
    private final AssetReferenceLockApi assets;
    private final SpecialRegistrationApi registrations;
    private final CurrentUserApi current;
    private final DataScopeChecker scope;
    private final ObjectProvider<EquipmentUsageGuard> guards;
    private final Clock clock;

    InspectionRegister(
            JdbcTemplate db,
            AssetReferenceLockApi assets,
            SpecialRegistrationApi registrations,
            CurrentUserApi current,
            DataScopeChecker scope,
            ObjectProvider<EquipmentUsageGuard> guards,
            Clock clock) {
        this.db = db;
        this.assets = assets;
        this.registrations = registrations;
        this.current = current;
        this.scope = scope;
        this.guards = guards;
        this.clock = clock;
    }

    public boolean blocked(UUID equipment) {
        var e = assets.lockEquipment(equipment);
        return e.usageBlocked() || guards.orderedStream().anyMatch(g -> g.blocked(equipment));
    }

    public boolean confirm(EquipmentUseStatusChanged event) {
        return !db.queryForList(
                        """
            select id from asset.equipment where id=? and use_status=? and updated_at=? for update
            """,
                        UUID.class,
                        event.equipmentId(),
                        event.newStatus(),
                        event.changedAt())
                .isEmpty();
    }

    public String registrationKind(UUID equipment) {
        var e = assets.lockEquipment(equipment);
        if (!e.specialEquipment()) throw new BizException(CommonErrors.NOT_FOUND);
        registrations.get(equipment);
        return db.queryForObject(
                "select se_kind_code from asset.equipment where id=?", String.class, equipment);
    }

    public void record(Outcome o) {
        var e = assets.lockEquipment(o.equipment());
        var actor = current.current().id();
        scope.requireWrite("EQUIPMENT", e.id());
        scope.requireWrite("COMPLIANCE", o.task());
        var now = OffsetDateTime.now(clock);
        if (!o.periodic()) throw new BizException(CommonErrors.BAD_REQUEST);
        {
            var reg = registrations.get(e.id());
            if (!e.specialEquipment()
                    || !reg.id().equals(o.registration())
                    || reg.version() != o.version()
                    || reg.lastInspectionDate() != null
                            && reg.lastInspectionDate().isAfter(o.date()))
                throw new BizException(CommonErrors.VERSION_CONFLICT);
            if (db.update(
                            """
                    update asset.special_equipment_reg set inspection_org=?,last_inspection_date=?,inspection_conclusion=?,
                    safety_grade=?,next_inspection_date=?,next_date_manual=true,updated_at=?,updated_by=?,version=version+1
                    where id=? and equipment_id=? and version=?
                    """,
                            o.agency(),
                            o.date(),
                            o.conclusion(),
                            o.grade(),
                            o.next(),
                            now,
                            actor,
                            reg.id(),
                            e.id(),
                            reg.version())
                    != 1) throw new BizException(CommonErrors.VERSION_CONFLICT);
        }
        var saved = registrations.get(e.id());
        if (saved.version() != o.version() + 1 || !saved.id().equals(o.registration()))
            throw new BizException(CommonErrors.VERSION_CONFLICT);
        org.springframework.transaction.support.TransactionSynchronizationManager
                .registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            public void beforeCommit(boolean readOnly) {
                                scope.requireWrite("EQUIPMENT", e.id());
                                scope.requireWrite("COMPLIANCE", o.task());
                                if (readOnly
                                        || !saved.equals(registrations.get(e.id()))
                                        || !actor.equals(current.current().id()))
                                    throw new BizException(CommonErrors.VERSION_CONFLICT);
                            }
                        });
    }
}
