package com.plant.eam.org.scenario;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.common.imports.ImportContext;
import com.plant.eam.common.imports.ImportRow;
import com.plant.eam.common.imports.ImportRowKey;
import com.plant.eam.org.app.OrgQualificationService;
import com.plant.eam.org.imports.OrgQualificationImportDef;
import com.plant.eam.org.support.OrgApiScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-ORG-011 T03 资格授权导入")
class AC_ORG_011_QualificationImportTest extends OrgApiScenarioSupport {

    @Autowired private OrgQualificationImportDef importDef;
    @Autowired private OrgQualificationService qualificationService;

    @Test
    void importMatchesValidityPeriodPreservesOmittedIssuerAndBindsRequiredAttachmentToRow()
            throws Exception {
        OrgOperator operator = createOrgOperator();
        authenticateAs(operator);
        String typeCode = createQualificationType("NONE", false);
        LocalDate firstStart = LocalDate.of(2026, 1, 1);
        ImportRow first = qualificationRow(operator, typeCode, firstStart, "CERT-" + code(), "");
        ImportContext context = new ImportContext(Map.of(), operator.userId(), Map.of());

        assertTrue(importDef.validate(first, context).valid());
        var created = importDef.upsert(first, context);
        assertTrue(created.created());
        jdbcTemplate.update(
                "update sys.org_person_qualification set issuer = ? where id = ?",
                "验收保留发证单位",
                created.id());

        var repeated = importDef.upsert(first, context);
        assertEquals(created.id(), repeated.id());
        assertTrue(!repeated.created());
        assertEquals(
                "验收保留发证单位",
                jdbcTemplate.queryForObject(
                        "select issuer from sys.org_person_qualification where id = ?",
                        String.class,
                        created.id()));

        ImportRow historicalPeriod =
                qualificationRow(
                        operator, typeCode, LocalDate.of(2027, 1, 1), "CERT-" + code(), "");
        assertTrue(importDef.validate(historicalPeriod, context).valid());
        var secondPeriod = importDef.upsert(historicalPeriod, context);
        assertTrue(secondPeriod.created());
        assertEquals(
                2,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.org_person_qualification where person_id = ? and qual_type_code = ?",
                        Integer.class,
                        operator.personId(),
                        typeCode));

        String requiredType = createQualificationType("NONE", true);
        ImportRow requiredWithoutFile =
                qualificationRow(
                        operator, requiredType, LocalDate.of(2026, 2, 1), "CERT-" + code(), "");
        var missingFile = importDef.validate(requiredWithoutFile, context);
        assertTrue(
                missingFile.errors().stream()
                        .anyMatch(error -> error.columnKey().equals("attachmentFileName")));

        UUID fileId = upload("QUALIFICATION", operator.session());
        assertNull(
                jdbcTemplate.queryForObject(
                        "select image_max_edge from sys.file_category_rule where category = 'QUALIFICATION'",
                        Integer.class));
        authenticateAs(operator);
        ImportRow requiredWithFile =
                qualificationRow(
                        operator,
                        requiredType,
                        LocalDate.of(2026, 2, 1),
                        "CERT-" + code(),
                        "scenario.jpg");
        ImportContext fileContext =
                new ImportContext(
                        Map.of(),
                        operator.userId(),
                        Map.of(),
                        Map.of(ImportRowKey.of(requiredWithFile), List.of(fileId)));
        assertEquals(List.of(fileId), fileContext.fileIds(requiredWithFile));
        assertTrue(importDef.validate(requiredWithFile, fileContext).valid());
        var withAttachment = importDef.upsert(requiredWithFile, fileContext);
        assertTrue(withAttachment.created());
        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.file_ref where doc_type = 'ORG_QUAL' and doc_id = ? and removed = false",
                        Integer.class,
                        withAttachment.id()));
        assertTrue(
                jdbcTemplate.queryForObject(
                        "select b.encrypted from sys.file_object o join sys.file_blob b on b.id = o.blob_id where o.id = ?",
                        Boolean.class,
                        fileId));
        String storedPath =
                jdbcTemplate.queryForObject(
                        "select v.root_path || '/' || b.rel_path from sys.file_object o join sys.file_blob b on b.id = o.blob_id join sys.file_volume v on v.code = b.volume_code where o.id = ?",
                        String.class,
                        fileId);
        assertTrue(Files.readAllBytes(Path.of(storedPath)).length > 5);
        assertEquals(
                "EAMF",
                new String(
                        Files.readAllBytes(Path.of(storedPath)),
                        0,
                        4,
                        java.nio.charset.StandardCharsets.US_ASCII));
        var downloaded =
                mockMvc.perform(
                                get("/api/v1/file/files/{id}/content", fileId)
                                        .session(operator.session()))
                        .andExpect(status().isOk())
                        .andExpect(content().contentTypeCompatibleWith("image/jpeg"))
                        .andReturn();
        assertTrue(
                javax.imageio.ImageIO.read(
                                new java.io.ByteArrayInputStream(
                                        downloaded.getResponse().getContentAsByteArray()))
                        != null);

        UUID unencryptedPhotoId = upload("PHOTO", operator.session());
        assertEquals(
                2,
                jdbcTemplate.queryForObject(
                        "select count(*) from sys.file_blob where sha256 = (select b.sha256 from sys.file_object o join sys.file_blob b on b.id = o.blob_id where o.id = ?)",
                        Integer.class,
                        fileId));
        assertFalse(
                jdbcTemplate.queryForObject(
                        "select b.encrypted from sys.file_object o join sys.file_blob b on b.id = o.blob_id where o.id = ?",
                        Boolean.class,
                        unencryptedPhotoId));

        authenticateAs(operator);
        String locationType = createQualificationType("LOCATION", false);
        ImportRow locationWithoutProvider =
                new ImportRow(
                        0,
                        "T03",
                        8,
                        Map.of(
                                "empNo",
                                        jdbcTemplate.queryForObject(
                                                "select emp_no from sys.org_person where id = ?",
                                                String.class,
                                                operator.personId()),
                                "qualTypeCode", locationType,
                                "locationCodes", "LOC-UNKNOWN",
                                "specialtyCodes", "",
                                "validFrom", "2026-03-01",
                                "validTo", "",
                                "certNo", "CERT-LOC",
                                "attachmentFileName", ""));
        assertTrue(
                importDef.validate(locationWithoutProvider, context).errors().stream()
                        .anyMatch(error -> error.columnKey().equals("locationCodes")));
    }

    private String createQualificationType(String scopeKind, boolean requiresAttachment) {
        String code = code();
        qualificationService.createType(
                new OrgQualificationService.QualificationTypeCommand(
                        code, "验收导入资格", "CERT", scopeKind, 12, 30, requiresAttachment, null, true));
        return code;
    }

    private ImportRow qualificationRow(
            OrgOperator operator,
            String typeCode,
            LocalDate validFrom,
            String certNo,
            String fileName) {
        String empNo =
                jdbcTemplate.queryForObject(
                        "select emp_no from sys.org_person where id = ?",
                        String.class,
                        operator.personId());
        return new ImportRow(
                0,
                "T03",
                2,
                Map.of(
                        "empNo",
                        empNo,
                        "qualTypeCode",
                        typeCode,
                        "locationCodes",
                        "",
                        "specialtyCodes",
                        "",
                        "validFrom",
                        validFrom.toString(),
                        "validTo",
                        "",
                        "certNo",
                        certNo,
                        "attachmentFileName",
                        fileName));
    }
}
