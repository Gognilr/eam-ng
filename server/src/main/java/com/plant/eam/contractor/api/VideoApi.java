package com.plant.eam.contractor.api;

import java.time.OffsetDateTime;
import java.util.*;

public interface VideoApi {
    Optional<String> playback(UUID location, OffsetDateTime at);

    default Optional<String> live(UUID location) {
        return playback(location, null);
    }

    UUID capture(UUID location, String docType, UUID document);
}
