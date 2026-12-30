package com.plant.eam.moc.spi;

import java.time.*;
import java.util.*;

public interface ImplementationSource {
    String type();

    record Evidence(UUID equipment, UUID location, OffsetDateTime closedAt) {}

    Evidence lock(UUID id, boolean forLink);
}
