package com.plant.eam.asset.api;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request;
import java.util.UUID;

/** B01第4节/Q-582：真实来源拥有方授权的独立拆装写命令，无手工修改权限或HTTP入口。 */
public interface EquipmentInstallationWriteApi {
    InstallationResult execute(Request source);

    record InstallationResult(UUID equipmentId, int version, boolean replayed) {}
}
