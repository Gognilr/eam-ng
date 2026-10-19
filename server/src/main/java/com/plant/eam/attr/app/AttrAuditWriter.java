package com.plant.eam.attr.app;

import com.plant.eam.attr.spi.AttrAuditEntry;
import com.plant.eam.attr.spi.AttrAuditPort;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class AttrAuditWriter {

    private final AttrAuditPort auditPort;

    AttrAuditWriter(AttrAuditPort auditPort) {
        this.auditPort = auditPort;
    }

    void write(
            String action, String docType, UUID docId, String summary, Map<String, Object> detail) {
        AttrActor actor = AttrActor.current();
        auditPort.log(
                new AttrAuditEntry(
                        action, docType, docId, actor.id(), actor.name(), summary, detail));
    }

    void writeAs(
            String action,
            String docType,
            UUID docId,
            UUID operatorId,
            String operatorName,
            String summary,
            Map<String, Object> detail) {
        auditPort.log(
                new AttrAuditEntry(
                        action, docType, docId, operatorId, operatorName, summary, detail));
    }
}
