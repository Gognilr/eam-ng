package com.plant.eam.inspection.api;

import static com.plant.eam.inspection.api.ExecutionModel.*;

import java.time.OffsetDateTime;
import java.util.*;

/** 当前身份的授权测量序列，按现场原时刻升序，区间左闭右开。 */
public interface InspectionQueryApi {
    List<MeasureSeriesPoint> series(
            UUID equipmentId,
            String itemCode,
            String pointCode,
            OffsetDateTime from,
            OffsetDateTime to);
}
