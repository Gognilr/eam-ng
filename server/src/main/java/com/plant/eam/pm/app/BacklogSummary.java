package com.plant.eam.pm.app;

import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
class BacklogSummary implements DocSummaryProvider {
    private final ObjectProvider<PmStore> store;

    BacklogSummary(ObjectProvider<PmStore> store) {
        this.store = store;
    }

    public String docType() {
        return "PM_BACKLOG";
    }

    public DocSummary summary(UUID id) {
        var s = store.getObject();
        s.require("backlog:view");
        var item = s.get("BACKLOG", id, false);
        return new DocSummary(
                item.title().split(" · ", 2)[0],
                "停机待办",
                item.status(),
                null,
                null,
                "/pm/backlog/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        return new ApprovalCard(List.of(new ApprovalField("待办编号", summary(id).docNo())), List.of());
    }
}
