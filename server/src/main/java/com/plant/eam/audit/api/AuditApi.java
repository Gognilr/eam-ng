package com.plant.eam.audit.api;

import java.util.UUID;

public interface AuditApi {
    UUID log(AuditCommand command);
}
