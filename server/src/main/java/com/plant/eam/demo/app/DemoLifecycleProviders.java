package com.plant.eam.demo.app;

import com.plant.eam.lifecycle.api.ApprovalCard;
import com.plant.eam.lifecycle.api.ApprovalField;
import com.plant.eam.lifecycle.api.DocRef;
import com.plant.eam.lifecycle.api.DocSummary;
import com.plant.eam.lifecycle.spi.DocLinkPermissionProvider;
import com.plant.eam.lifecycle.spi.DocSummaryProvider;
import com.plant.eam.org.api.OrgQueryApi;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "test"})
class DemoLifecycleProviders implements DocSummaryProvider, DocLinkPermissionProvider {

    private static final String DOC_TYPE = "DEMO_REQ";
    private final DemoRequestService requestService;
    private final OrgQueryApi orgQueryApi;

    DemoLifecycleProviders(DemoRequestService requestService, OrgQueryApi orgQueryApi) {
        this.requestService = requestService;
        this.orgQueryApi = orgQueryApi;
    }

    @Override
    public String docType() {
        return DOC_TYPE;
    }

    @Override
    public String permissionCode(DocRef source) {
        return "demo:request:create";
    }

    @Override
    public DocSummary summary(UUID docId) {
        var request = requestService.get(docId);
        String orgName = orgQueryApi.unit(request.ownerOrgId()).name();
        return new DocSummary(
                request.id().toString(),
                request.title(),
                request.status(),
                null,
                orgName,
                "/demo/requests/" + request.id());
    }

    @Override
    public ApprovalCard approvalCard(UUID docId) {
        var request = requestService.get(docId);
        return new ApprovalCard(
                List.of(
                        new ApprovalField("单号", request.id().toString()),
                        new ApprovalField("标题", request.title()),
                        new ApprovalField("状态", request.status())),
                List.of());
    }
}
