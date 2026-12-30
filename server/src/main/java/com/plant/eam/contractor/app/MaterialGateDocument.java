package com.plant.eam.contractor.app;

import static com.plant.eam.contractor.app.ContractorAccess.*;

import com.plant.eam.approval.api.*;
import com.plant.eam.asset.api.*;
import com.plant.eam.audit.api.*;
import com.plant.eam.authz.api.*;
import com.plant.eam.common.*;
import com.plant.eam.common.api.*;
import com.plant.eam.common.security.*;
import com.plant.eam.config.api.*;
import com.plant.eam.contractor.api.*;
import com.plant.eam.contractor.app.GateForms.*;
import com.plant.eam.iam.api.*;
import com.plant.eam.integration.api.*;
import com.plant.eam.lifecycle.api.*;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import com.plant.eam.notify.api.*;
import com.plant.eam.org.api.*;
import com.plant.eam.rule.api.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;

@org.springframework.stereotype.Component
@NoDataScope(reason = "只为原单提供所属范围，摘要另核当前查看权和单据范围")
class MaterialGateDocument implements DocScopeApi, DocSummaryProvider {
    private final JdbcTemplate db;
    private final ObjectProvider<GateAccess> guard;
    private final ObjectProvider<ContractorAccess> access;

    MaterialGateDocument(
            JdbcTemplate db,
            ObjectProvider<GateAccess> guard,
            ObjectProvider<ContractorAccess> access) {
        this.db = db;
        this.guard = guard;
        this.access = access;
    }

    public String docType() {
        return "MATERIAL_PASS";
    }

    public Optional<DocumentScope> scopeOf(UUID id) {
        return db
                .query(
                        "select owner_org_id,specialty_code from contractor.material_pass where id=?",
                        (r, n) ->
                                new DocumentScope(
                                        Set.of(r.getObject(1, UUID.class)),
                                        r.getString(2),
                                        null,
                                        true,
                                        true,
                                        false),
                        id)
                .stream()
                .findFirst();
    }

    public DocSummary summary(UUID id) {
        access.getObject().require("material:view");
        var row = guard.getObject().read(docType(), id, false, false);
        return new DocSummary(
                (String) row.get("doc_no"),
                (String) row.get("reason"),
                (String) row.get("status"),
                null,
                null,
                "/contractor/materials/" + id);
    }

    public ApprovalCard approvalCard(UUID id) {
        var doc = summary(id);
        return new ApprovalCard(
                List.of(new ApprovalField("单号", doc.docNo()), new ApprovalField("事由", doc.title())),
                List.of());
    }
}
