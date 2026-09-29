package com.plant.eam.schedule.spi;

import com.plant.eam.schedule.api.DueItem;
import java.util.List;

/** Handles due instances for one owner type. */
public interface DueHandler {

    String ownerType();

    void onDue(List<DueItem> dues);
}
