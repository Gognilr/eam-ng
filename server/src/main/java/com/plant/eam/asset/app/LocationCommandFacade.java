package com.plant.eam.asset.app;

import com.plant.eam.asset.api.*;
import com.plant.eam.common.security.NoDataScope;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 02 3.4/Q-434：写入及范围内读回在同一app事务，控制器只处理HTTP。 */
@Service
@Transactional
@NoDataScope(reason = "委托位置服务执行实时权限、完整旧新写范围与读回范围；不提供放行路径")
public class LocationCommandFacade {
    private final LocationOwnerService owner;
    private final LocationMaintenanceService maintenance;
    private final LocationQueryService query;

    public LocationCommandFacade(
            @Qualifier("locationOwnerService") LocationOwnerService owner,
            LocationMaintenanceService maintenance,
            LocationQueryService query) {
        this.owner = owner;
        this.maintenance = maintenance;
        this.query = query;
    }

    public LocationOwnerResult setOwner(UUID id, int version, UUID ownerId, String reason) {
        int affected = owner.setOwner(id, version, ownerId, reason);
        return new LocationOwnerResult(query.get(id), affected);
    }

    public LocationRef create(LocationCreateRequest request) {
        return query.get(maintenance.create(request));
    }

    public LocationRef update(UUID id, LocationUpdateRequest request) {
        maintenance.update(id, request);
        return query.get(id);
    }

    public LocationRef move(UUID id, int version, UUID parent, String reason) {
        maintenance.move(id, version, parent, reason);
        return query.get(id);
    }

    public LocationRef status(UUID id, int version, boolean enable, String reason) {
        maintenance.status(id, version, enable, reason);
        return query.get(id);
    }

    public PositionGroupRef createGroup(PositionGroupRequest request) {
        return maintenance.group(maintenance.createGroup(request));
    }

    public PositionGroupRef updateGroup(UUID id, PositionGroupRequest request) {
        maintenance.updateGroup(id, request);
        return maintenance.group(id);
    }
}
