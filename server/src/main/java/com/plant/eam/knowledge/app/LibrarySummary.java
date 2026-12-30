package com.plant.eam.knowledge.app;

import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;

@org.springframework.stereotype.Component
class LibrarySummary implements DocSummaryProvider {
    private final ObjectProvider<ControlledLibrary> desk;

    public LibrarySummary(ObjectProvider<ControlledLibrary> desk) {
        this.desk = desk;
    }

    public String docType() {
        return "KB_DOC";
    }

    public DocSummary summary(UUID id) {
        var edition = desk.getObject().detail(id);
        return new DocSummary(
                edition.number(),
                edition.title(),
                edition.status(),
                null,
                null,
                "/knowledge/documents/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        var row = summary(id);
        return new ApprovalCard(
                List.of(new ApprovalField("原件", row.title()), new ApprovalField("编号", row.docNo())),
                List.of());
    }
}
