package com.plant.eam.contractor.app;

import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;

@org.springframework.stereotype.Component
class AdmissionSummary implements DocSummaryProvider {
    private final ObjectProvider<AdmissionDesk> desk;

    public AdmissionSummary(ObjectProvider<AdmissionDesk> desk) {
        this.desk = desk;
    }

    public String docType() {
        return "CONTRACTOR_ADMISSION";
    }

    public DocSummary summary(UUID id) {
        var service = desk.getObject();
        var data = service.dossier(service.admission(id));
        var row =
                data.admissions().stream()
                        .filter(a -> a.id().equals(id))
                        .findFirst()
                        .orElseThrow(ContractorAccess::absent);
        return new DocSummary(
                id.toString(),
                data.company().name(),
                row.status(),
                null,
                null,
                "/contractor/admissions/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        var row = summary(id);
        return new ApprovalCard(
                List.of(new ApprovalField("原件", row.title()), new ApprovalField("编号", row.docNo())),
                List.of());
    }
}
