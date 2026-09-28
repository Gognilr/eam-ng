package com.plant.eam.audit.app;

import com.plant.eam.attr.spi.AttrAuditEntry;
import com.plant.eam.attr.spi.AttrAuditPort;
import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import org.springframework.stereotype.Component;

/** 把属性模板审计端口适配到统一审计日志。 */
@Component
class AttrAuditAdapter implements AttrAuditPort {

    private final AuditApi auditApi;

    AttrAuditAdapter(AuditApi auditApi) {
        this.auditApi = auditApi;
    }

    @Override
    public void log(AttrAuditEntry entry) {
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        entry.action(),
                        "attr",
                        entry.docType(),
                        entry.docId(),
                        entry.operatorId(),
                        entry.operatorName(),
                        entry.summary(),
                        entry.detail()));
    }
}
