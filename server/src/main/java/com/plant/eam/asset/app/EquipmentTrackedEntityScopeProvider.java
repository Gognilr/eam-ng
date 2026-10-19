package com.plant.eam.asset.app;

import com.plant.eam.asset.api.EquipmentApi;
import com.plant.eam.audit.spi.TrackedEntityScopeProvider;
import com.plant.eam.common.CommonErrors;
import com.plant.eam.common.api.BizException;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Q-539/540：字段历史沿设备查看权限和实时对象READ，不借用全局审计权限。 */
@Component
public class EquipmentTrackedEntityScopeProvider implements TrackedEntityScopeProvider {
    private final EquipmentApi equipment;

    public EquipmentTrackedEntityScopeProvider(EquipmentApi equipment) {
        this.equipment = equipment;
    }

    @Override
    public String entityType() {
        return "EQUIPMENT";
    }

    @Override
    public void requireRead(UUID id) {
        if (equipment.get(id) == null) throw new BizException(CommonErrors.NOT_FOUND);
    }
}
