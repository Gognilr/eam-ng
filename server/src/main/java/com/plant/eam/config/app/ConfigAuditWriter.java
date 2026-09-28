package com.plant.eam.config.app;

import com.plant.eam.config.spi.ConfigAuditEntry;
import com.plant.eam.config.spi.ConfigAuditPort;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class ConfigAuditWriter {

    private final ConfigAuditPort auditPort;

    ConfigAuditWriter(ConfigAuditPort auditPort) {
        this.auditPort = auditPort;
    }

    void write(String action, String docType, UUID id, String summary, Map<String, Object> detail) {
        ConfigActor actor = ConfigActor.current();
        auditPort.log(
                new ConfigAuditEntry(
                        action,
                        docType,
                        id,
                        actor.id(),
                        actor.name(),
                        summary,
                        Map.copyOf(detail)));
    }
}
