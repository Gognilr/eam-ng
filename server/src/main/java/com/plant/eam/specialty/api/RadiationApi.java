package com.plant.eam.specialty.api;

import java.util.*;

public interface RadiationApi {
    record RadSourceRef(
            UUID id, UUID equipment, UUID location, String sourceNo, String description) {}

    List<RadSourceRef> nearby(UUID locationId);
}
