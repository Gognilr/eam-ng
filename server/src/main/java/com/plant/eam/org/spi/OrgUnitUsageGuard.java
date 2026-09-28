package com.plant.eam.org.spi;

import java.util.UUID;

/** Checks external references before an organization unit is disabled. */
public interface OrgUnitUsageGuard {

    boolean usedAsLocationOwner(UUID orgUnitId);
}
