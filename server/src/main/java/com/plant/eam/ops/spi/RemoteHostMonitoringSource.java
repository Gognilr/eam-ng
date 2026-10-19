package com.plant.eam.ops.spi;

import java.util.Optional;

/** Q-382：实际可信跨机观测，当前不可用时空返回，禁止复用历史正常样本。 */
public interface RemoteHostMonitoringSource {
    Optional<RemoteHostMonitoringSample> sample(HostRole role);

    enum HostRole {
        BACKUP,
        DMZ
    }
}
