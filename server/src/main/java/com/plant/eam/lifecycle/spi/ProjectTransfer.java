package com.plant.eam.lifecycle.spi;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** 原单事务内双向核对；回传本身不构成验收。 */
public interface ProjectTransfer {
    record Source(
            String type,
            UUID id,
            int version,
            UUID equipment,
            UUID location,
            String content,
            BigDecimal estimate) {}

    record Fulfilled(
            UUID project,
            UUID item,
            UUID order,
            UUID completion,
            OffsetDateTime at,
            String type,
            UUID source,
            int sourceVersion,
            UUID equipment)
            implements com.plant.eam.common.api.DomainEvent {}

    interface Sender {
        String sourceType();

        Source original(UUID id, int version);
    }

    UUID receive(String type, UUID source, int version);

    boolean proven(Fulfilled result);
}
