package com.plant.eam.maint.spi;

import com.plant.eam.maint.api.WorkOrderApi.*;
import java.util.UUID;

/** B03 负责原发现、原任务与原件权限，调用方不能自报读数、报告人、实物或照片。 */
public interface RepairSource {
    Source resolve(Request request, boolean confirm);

    boolean visible(UUID anomaly);

    void prepared(Request request, UUID draft, UUID order);

    void requireCurrent(Source source, UUID order);

    void submitted(Source source, Result order);
}
