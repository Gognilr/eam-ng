package com.plant.eam.audit.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.config.spi.ConfigAuditEntry;
import com.plant.eam.config.spi.ConfigAuditPort;
import org.springframework.stereotype.Component;

/** 把系统配置审计端口适配到统一的审计日志。 */
@Component
class ConfigAuditAdapter implements ConfigAuditPort {

    private final AuditApi auditApi;

    ConfigAuditAdapter(AuditApi auditApi) {
        this.auditApi = auditApi;
    }

    @Override
    public void log(ConfigAuditEntry entry) {
        auditApi.log(
                new AuditCommand(
                        "CONFIG",
                        entry.action(),
                        "config",
                        entry.docType(),
                        entry.docId(),
                        entry.operatorId(),
                        entry.operatorName(),
                        entry.summary(),
                        entry.detail()));
    }
}
