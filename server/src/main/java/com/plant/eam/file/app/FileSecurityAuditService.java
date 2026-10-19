package com.plant.eam.file.app;

import com.plant.eam.audit.api.AuditApi;
import com.plant.eam.audit.api.AuditCommand;
import com.plant.eam.iam.api.CurrentUserApi;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
class FileSecurityAuditService {

    private final AuditApi auditApi;
    private final CurrentUserApi currentUserApi;

    FileSecurityAuditService(AuditApi auditApi, CurrentUserApi currentUserApi) {
        this.auditApi = auditApi;
        this.currentUserApi = currentUserApi;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void virusScanRejected(String errorCode) {
        auditApi.log(
                new AuditCommand(
                        "SECURITY",
                        "VIRUS_SCAN_REJECTED",
                        "file",
                        null,
                        null,
                        currentUserApi.current().id(),
                        null,
                        "文件病毒扫描未通过",
                        Map.of("errorCode", errorCode)));
    }
}
