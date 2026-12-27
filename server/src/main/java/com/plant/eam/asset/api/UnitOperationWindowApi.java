package com.plant.eam.asset.api;

import java.time.OffsetDateTime;
import java.util.*;

/** 仅供真实装置人工登记来源实现。窗口起点由登记方明确，不从设备事件推断或反推提前量。 */
public interface UnitOperationWindowApi {
    enum Kind {
        AFTER_START,
        BEFORE_STOP
    }

    record Window(UUID registrationId, UUID unitId, Kind kind, OffsetDateTime windowStart) {}

    List<Window> registered(UUID unitId, Kind kind, OffsetDateTime since, OffsetDateTime until);
}
