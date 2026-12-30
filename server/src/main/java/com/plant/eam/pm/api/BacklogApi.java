package com.plant.eam.pm.api;

import com.plant.eam.pm.api.PmModel.*;
import java.util.*;

public interface BacklogApi {
    UUID add(String source, UUID origin, Backlog command);

    List<PmView> openItems(UUID unit);

    void markPlanned(List<UUID> ids, UUID project);

    void cancel(UUID item, int version, String reason);
}
