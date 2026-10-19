package com.plant.eam.feature.spi;

import com.plant.eam.feature.api.ModuleImpactItem;
import java.util.List;

/** Supplies module-owned operational impact details before a module is disabled. */
public interface ModuleToggleImpactProvider {

    String moduleCode();

    List<ModuleImpactItem> impacts();
}
