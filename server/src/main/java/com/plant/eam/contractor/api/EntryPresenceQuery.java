package com.plant.eam.contractor.api;

import java.util.UUID;
import java.time.LocalDate;

public interface EntryPresenceQuery {
    boolean enteredOn(UUID person,LocalDate day);
    boolean isInside(UUID person);
    boolean canWork(UUID person,UUID location,java.util.Set<String> certificates);
}
