package com.plant.eam.asset.api;

import java.util.UUID;

public interface RepairIdentityApi {
    boolean matches(UUID actor, UUID equipment, UUID installation, String code, String useStatus);
}
