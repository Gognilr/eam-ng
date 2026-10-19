package com.plant.eam.ops.api;

import java.time.OffsetDateTime;
import java.util.UUID;

public record ReleaseView(
        UUID id,
        String releaseVersion,
        OffsetDateTime buildTime,
        String gitCommit,
        OffsetDateTime firstStartedAt,
        String previousVersion) {}
