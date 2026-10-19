package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.imports.ImportRow;
import com.plant.eam.org.app.OrgCatalogService;
import com.plant.eam.org.app.OrgUnitCommandService;
import com.plant.eam.org.imports.OrgUnitImportDef;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-ORG-009 T01 组织导入")
class AC_ORG_009_OrganizationImportTest extends OrgApiScenarioSupport {

    @Autowired private OrgUnitImportDef importDef;
    @Autowired private OrgCatalogService catalogService;
    @Autowired private OrgUnitCommandService orgUnitService;

    @Test
    void rootAndChildImportsUseCodesAndRepeatedRowsUpdateTheSameUnits() {
        OrgOperator operator = createOrgOperator();
        authenticateAs(operator);
        String typeCode = catalogService.types(false).getFirst().code();
        String tagCode = code();
        catalogService.createTag(
                new OrgCatalogService.TagCommand(tagCode, "导入标签", null, false, true));
        ImportContext context = new ImportContext(Map.of(), operator.userId(), Map.of());
        ImportRow root =
                new ImportRow(
                        0,
                        "T01",
                        2,
                        Map.of(
                                "orgName",
                                "导入根组织-" + code(),
                                "parentOrgCode",
                                "",
                                "orgTypeCode",
                                typeCode,
                                "tagCodes",
                                tagCode,
                                "sort",
                                10));

        var rootValidation = importDef.validate(root, context);
        assertTrue(rootValidation.valid(), rootValidation.errors().toString());
        var createdRoot = importDef.upsert(root, context);
        assertTrue(createdRoot.created());
        assertTrue(createdRoot.generatedValues().containsKey("orgUnitCode"));
        var repeatedRoot = importDef.upsert(root, context);
        assertFalse(repeatedRoot.created());
        assertEquals(createdRoot.id(), repeatedRoot.id());
        assertEquals(List.of(tagCode), orgUnitService.get(createdRoot.id()).tagCodes());

        ImportRow child =
                new ImportRow(
                        0,
                        "T01",
                        3,
                        Map.of(
                                "orgName",
                                "导入子组织-" + code(),
                                "parentOrgCode",
                                createdRoot.generatedValues().get("orgUnitCode"),
                                "orgTypeCode",
                                typeCode,
                                "tagCodes",
                                "",
                                "sort",
                                20));
        assertTrue(importDef.validate(child, context).valid());
        var createdChild = importDef.upsert(child, context);
        assertTrue(createdChild.created());
        assertEquals(createdRoot.id(), orgUnitService.get(createdChild.id()).parentId());
    }
}
