package com.plant.eam.common;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private final Clock clock;

    public Ids(Clock clock) {
        this.clock = clock;
    }

    public UUID newId() {
        long timestamp = clock.millis();
        long most = (timestamp & 0x0000ffffffffffffL) << 16;
        most |= 0x7000L | (RANDOM.nextLong() & 0x0fffL);
        long least = RANDOM.nextLong();
        least &= 0x3fffffffffffffffL;
        least |= 0x8000000000000000L;
        return new UUID(most, least);
    }
}
