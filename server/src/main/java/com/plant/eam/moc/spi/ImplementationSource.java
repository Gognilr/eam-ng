package com.plant.eam.moc.spi;

import java.util.*;
import java.time.*;
import java.math.BigDecimal;

public interface ImplementationSource {
    String type();
    record Evidence(UUID equipment,UUID location,OffsetDateTime closedAt){}
    Evidence lock(UUID id,boolean forLink);
}
