package com.plant.eam.contractor.api;

import java.time.LocalDate;
import java.util.UUID;

public interface EntryPresenceQuery {
    boolean enteredOn(UUID person, LocalDate day);

    boolean isInside(UUID person);

    boolean canWork(UUID person, UUID location, java.util.Set<String> certificates);
}
