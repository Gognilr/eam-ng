package com.plant.eam.print.api;

import java.util.UUID;

public interface ArchivePdfApi {
    record Rendered(UUID templateVersion, byte[] bytes) {}

    Rendered renderPublished(String code, UUID docId);
}
