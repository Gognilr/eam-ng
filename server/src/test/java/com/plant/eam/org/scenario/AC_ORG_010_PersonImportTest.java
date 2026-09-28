package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.plant.eam.common.api.BizException;
import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.imports.ImportFieldError;
import com.plant.eam.common.imports.ImportRow;
import com.plant.eam.org.app.OrgCatalogService;
import com.plant.eam.org.app.OrgPersonPostService;
import com.plant.eam.org.app.OrgPersonService;
import com.plant.eam.org.app.OrgUnitCommandService;
import com.plant.eam.org.app.OrgUnitView;
import com.plant.eam.org.imports.OrgPersonImportDef;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-ORG-010 T02 人员和任职导入")
class AC_ORG_010_PersonImportTest extends OrgApiScenarioSupport {

    @Autowired private OrgPersonImportDef importDef;
    @Autowired private OrgCatalogService catalogService;
    @Autowired private OrgUnitCommandService unitService;
    @Autowired private OrgPersonService personService;
    @Autowired private OrgPersonPostService personPostService;

    @Test
    void importUpsertsPersonAndMatchingAppointmentAndKeepsBlankMobile() {
        OrgOperator operator = createOrgOperator();
        authenticateAs(operator);
        OrgUnitView unit = unitService.get(operator.orgUnitId());
        PostFixture fixture = createPost(unit.id());
        LocalDate startDate =
                LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai")).plusDays(2);
        String empNo = "IMP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        ImportContext context = new ImportContext(Map.of(), operator.userId(), Map.of());
        ImportRow first =
                personRow(empNo, "导入人员", unit.code(), fixture, startDate, "13800001111", false);

        var validation = importDef.validate(first, context);
        assertTrue(validation.valid(), validation.errors().toString());
        var created = importDef.upsert(first, context);
        assertTrue(created.created());
        OrgPersonService.PersonView saved =
                personService.findByEmployeeNo(empNo, null).orElseThrow();
        assertNotNull(saved.mobileMasked());
        assertEquals(1, personPostService.list(saved.id(), null).size());

        ImportRow repeated = personRow(empNo, "更新姓名", unit.code(), fixture, startDate, "", false);
        assertTrue(importDef.validate(repeated, context).valid());
        var updated = importDef.upsert(repeated, context);
        assertEquals(created.id(), updated.id());
        assertTrue(!updated.created());
        OrgPersonService.PersonView afterUpdate =
                personService.findByEmployeeNo(empNo, null).orElseThrow();
        assertEquals("更新姓名", afterUpdate.name());
        assertEquals(saved.mobileMasked(), afterUpdate.mobileMasked());
        assertEquals(1, personPostService.list(afterUpdate.id(), null).size());

        ImportRow accountRequest =
                personRow(empNo, "更新姓名", unit.code(), fixture, startDate, "", true);
        List<ImportFieldError> errors = importDef.validate(accountRequest, context).errors();
        assertTrue(errors.stream().anyMatch(error -> error.columnKey().equals("openAccount")));
    }

    @Test
    void importRejectsOutOfScopeOrganizationWithoutCreatingPerson() {
        OrgOperator operator = createOrgOperator();
        authenticateAs(operator);
        OrgUnitView otherUnit = unitService.get(operator.otherOrgUnitId());
        PostFixture fixture = createPost(otherUnit.id());
        String empNo = "IMP-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        LocalDate startDate = LocalDate.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        ImportRow row = personRow(empNo, "越权人员", otherUnit.code(), fixture, startDate, "", false);
        ImportContext context = new ImportContext(Map.of(), operator.userId(), Map.of());

        assertTrue(importDef.validate(row, context).valid());
        assertThrows(BizException.class, () -> importDef.upsert(row, context));
        assertEquals(
                0,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_person where emp_no = ?",
                        Integer.class,
                        empNo));
    }

    private PostFixture createPost(UUID orgUnitId) {
        String dutyCode = code();
        String postCode = code();
        catalogService.createDuty(
                new OrgCatalogService.DutyCommand(dutyCode, "导入职务", 1, null, true));
        catalogService.createPost(
                new OrgCatalogService.PostCommand(
                        postCode, "导入岗位", orgUnitId, dutyCode, null, 0, true));
        return new PostFixture(postCode, dutyCode);
    }

    private ImportRow personRow(
            String empNo,
            String name,
            String orgUnitCode,
            PostFixture fixture,
            LocalDate startDate,
            String mobile,
            boolean openAccount) {
        return new ImportRow(
                0,
                "T02",
                2,
                Map.ofEntries(
                        Map.entry("empNo", empNo),
                        Map.entry("name", name),
                        Map.entry("personType", "EMPLOYEE"),
                        Map.entry("orgUnitCode", orgUnitCode),
                        Map.entry("postCode", fixture.postCode()),
                        Map.entry("dutyCode", fixture.dutyCode()),
                        Map.entry("specialtyCodes", ""),
                        Map.entry("mobile", mobile),
                        Map.entry("startDate", startDate.toString()),
                        Map.entry("endDate", ""),
                        Map.entry("primaryPost", true),
                        Map.entry("openAccount", openAccount)));
    }

    private record PostFixture(String postCode, String dutyCode) {}
}
