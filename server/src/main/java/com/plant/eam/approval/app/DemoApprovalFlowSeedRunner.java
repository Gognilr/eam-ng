package com.plant.eam.approval.app;

import com.plant.eam.approval.api.ApprovalFlowDefinition;
import java.io.InputStream;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile({"dev", "test"})
class DemoApprovalFlowSeedRunner implements ApplicationRunner {

    private final ObjectMapper objectMapper;
    private final ApprovalFlowManagementService flowService;

    DemoApprovalFlowSeedRunner(
            ObjectMapper objectMapper, ApprovalFlowManagementService flowService) {
        this.objectMapper = objectMapper;
        this.flowService = flowService;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        List<String> resources =
                List.of(
                        "db/seed/default/approval/flows/DEMO_SINGLE_APPROVAL.json",
                        "db/seed/default/approval/flows/ASSET_CHANGE_STD.json",
                        "db/seed/default/approval/flows/ASSET_SCRAP.json",
                        "db/seed/default/approval/flows/MOC_GENERAL.json",
                        "db/seed/default/approval/flows/SPEC_RELAY_STD.json",
                        "db/seed/default/approval/flows/MOC_SIGNIFICANT.json",
                        "db/seed/default/approval/flows/MOC_MAJOR.json",
                        "db/seed/default/approval/flows/PRJ_APPROVAL_STD.json",
                        "db/seed/default/approval/flows/PRJ_DESIGN_STD.json",
                        "db/seed/default/approval/flows/PRJ_CHANGE_STD.json",
                        "db/seed/default/approval/flows/PRJ_CHANGE_LARGE.json",
                        "db/seed/default/approval/flows/PRJ_SCOPE_CHANGE_STD.json",
                        "db/seed/default/approval/flows/PRJ_PSSR_STD.json",
                        "db/seed/default/approval/flows/KB_DRAWING_STD.json",
                        "db/seed/default/approval/flows/RPT_MONTHLY_STD.json");
        for (String path : resources) {
            ClassPathResource resource = new ClassPathResource(path);
            try (InputStream input = resource.getInputStream()) {
                for (JsonNode item : objectMapper.readTree(input)) {
                    seed(item);
                }
            }
        }
    }

    private void seed(JsonNode item) {
        ApprovalFlowDefinition definition =
                objectMapper.convertValue(item.path("content"), ApprovalFlowDefinition.class);
        flowService.seedDefault(definition);
    }
}
