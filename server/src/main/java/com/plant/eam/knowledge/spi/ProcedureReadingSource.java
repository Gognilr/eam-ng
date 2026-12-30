package com.plant.eam.knowledge.spi;

import java.util.*;

public interface ProcedureReadingSource {
    record Original(String title, String route) {}

    Optional<Original> readable(UUID userId, UUID versionId);
}
