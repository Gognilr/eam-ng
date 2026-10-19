package com.plant.eam.asset.api;

import com.plant.eam.asset.spi.EquipmentBusinessSourceProvider.Request;
import java.util.UUID;

/** B01第6节/Q-546/Q-550：来源业务动作授权与设备WRITE，不附加手工录入或view权限。 */
public interface EquipmentBusinessWriteApi {
    RecordedEvent recordEvent(Request source);

    ChangedStatus setUseStatus(Request source);

    ChangedStatus setTechStatus(Request source);

    record ChangedStatus(
            UUID equipmentId, String status, int version, boolean changed, boolean replayed) {}

    record RecordedEvent(UUID equipmentId, UUID eventId, int version, boolean replayed) {}
}
