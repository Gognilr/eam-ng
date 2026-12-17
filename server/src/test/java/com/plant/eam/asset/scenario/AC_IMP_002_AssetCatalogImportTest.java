package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.support.ClassificationCatalogFixtures;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.imports.api.ImportJobView;
import com.plant.eam.imports.app.ImportService;
import com.plant.eam.support.DemoIntegrationTest;
import java.io.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@DisplayName("AC-IMP-002 T05/T06 真实导入中心行错误、范围和显式维护；不代表全部模板或容量验收")
class AC_IMP_002_AssetCatalogImportTest extends AuthzScenarioSupport {
    @Autowired ImportService imports;
    @Autowired FileApi files;

    private static final String MAKERS = "T05_MANUFACTURER", MODELS = "T06_MODEL";
    private final String maker = "验收制造商" + UUID.randomUUID();
    private final UUID leaf = UUID.randomUUID();
    private final Map<String, Object> params = Map.of("classId", leaf.toString());

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void manufacturerRequiresCurrentIdentityForUpdatesAndPreservesOtherFields() throws Exception {
        signIn("WRITE");
        var first = Map.of("name", maker, "country", "甲", "shortName", "厂方");
        assertThat(commit(upload(MAKERS, Map.of(), first)).createdRows()).isOne();
        UUID id =
                authzJdbc.queryForObject(
                        "select id from asset.manufacturer where name=?", UUID.class, maker);
        assertThat(commit(upload(MAKERS, Map.of(), first)).replayedRows()).isOne();
        assertThat(version(id)).isZero();
        var duplicate = upload(MAKERS, Map.of(), first, first);
        assertThat(duplicate.errorRows()).isEqualTo(2);
        assertThat(duplicate.availableActions()).isEmpty();
        assertThat(upload(MAKERS, Map.of(), Map.of("name", maker, "country", "乙")).errorRows())
                .isOne();
        assertThat(
                        upload(
                                        MAKERS,
                                        Map.of(),
                                        Map.of(
                                                "name",
                                                maker,
                                                "country",
                                                "乙",
                                                "manufacturerId",
                                                UUID.randomUUID().toString(),
                                                "version",
                                                "0"))
                                .errorRows())
                .isOne();
        var edit =
                Map.of(
                        "name",
                        maker,
                        "country",
                        "乙",
                        "manufacturerId",
                        id.toString(),
                        "version",
                        "0");
        assertThat(commit(upload(MAKERS, Map.of(), edit)).updatedRows()).isOne();
        assertThat(version(id)).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select short_name from asset.manufacturer where id=?",
                                String.class,
                                id))
                .isEqualTo("厂方");
        assertThat(upload(MAKERS, Map.of(), edit).errorRows()).isOne();

        var pending =
                upload(
                        MAKERS,
                        Map.of(),
                        Map.of(
                                "name",
                                maker,
                                "country",
                                "丙",
                                "manufacturerId",
                                id.toString(),
                                "version",
                                "1"));
        authzJdbc.update(
                "update asset.manufacturer set version=version+1,country='外部变更' where id=?", id);
        assertThat(imports.confirm(pending.id(), pending.version()).status()).isEqualTo("FAILED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select country from asset.manufacturer where id=?",
                                String.class,
                                id))
                .isEqualTo("外部变更");
    }

    @Test
    void publishedParametersAreOptionalForModelsAndPreservedByPatch() throws Exception {
        signIn("WRITE");
        commit(upload(MAKERS, Map.of(), Map.of("name", maker)));
        var row = model("A");
        row.put("attr.power", "8");
        var added = commit(upload(MODELS, params, row));
        assertThat(added.createdRows()).isOne();
        UUID id =
                authzJdbc.queryForObject(
                        "select id from asset.model where class_id=? and model_no='A'",
                        UUID.class,
                        leaf);
        assertThat(commit(upload(MODELS, params, row)).replayedRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.model where id=?", Integer.class, id))
                .isZero();
        var edit = model("A");
        edit.put("modelId", id.toString());
        edit.put("version", "0");
        edit.put("attr.series", "S");
        assertThat(commit(upload(MODELS, params, edit)).updatedRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select common_attrs->>'power' from asset.model where id=?",
                                String.class,
                                id))
                .isEqualTo("8");
        assertThat(
                        authzJdbc.queryForObject(
                                "select common_attrs->>'series' from asset.model where id=?",
                                String.class,
                                id))
                .isEqualTo("S");

        var other = model("B");
        other.put("attr.power", "101");
        var manual = model("C");
        manual.put("manualFileName", "说明书.pdf");
        var wrong = model("D");
        wrong.put("classCode", "旧子类");
        var invalid = upload(MODELS, params, other, manual, wrong);
        assertThat(invalid.errorRows()).isEqualTo(3);
        assertThat(invalid.availableActions()).isEmpty();
        assertThat(invalid.rowIssues())
                .anyMatch(
                        issue ->
                                issue.rowNumber() == 4
                                        && "manualFileName".equals(issue.columnKey())
                                        && issue.message().contains("说明书"));
        try (var wb =
                new XSSFWorkbook(
                        new ByteArrayInputStream(imports.errors(invalid.id()).content()))) {
            var sheet = wb.getSheetAt(0);
            assertThat(
                            sheet.getRow(2)
                                    .getCell(sheet.getRow(2).getLastCellNum() - 1)
                                    .getStringCellValue())
                    .contains("attr.power");
            assertThat(
                            sheet.getRow(3)
                                    .getCell(sheet.getRow(3).getLastCellNum() - 1)
                                    .getStringCellValue())
                    .contains("说明书");
            assertThat(
                            sheet.getRow(4)
                                    .getCell(sheet.getRow(4).getLastCellNum() - 1)
                                    .getStringCellValue())
                    .contains("classCode");
        }
        var candidate = upload(MODELS, params, model("E"));
        authzJdbc.update("update asset.manufacturer set version=version+1 where name=?", maker);
        assertThat(imports.confirm(candidate.id(), candidate.version()).status())
                .isEqualTo("FAILED");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.model where class_id=?",
                                Integer.class,
                                leaf))
                .isOne();
    }

    @Test
    @DisplayName("AC-IMP-002 实际下载错误表后原表修正重传，无重复列或陈旧错误")
    void generatedErrorWorkbookCanBeCorrectedAndUploadedAgain() throws Exception {
        var session = signIn("WRITE");
        var bad =
                upload(
                        MAKERS,
                        Map.of(),
                        Map.of("name", maker, "country", "错误".repeat(51)),
                        Map.of("name", maker + "二", "shortName", "错误".repeat(51)));
        assertThat(bad.errorRows()).isEqualTo(2);
        byte[] firstFile = downloadErrors(bad.id(), session);
        ImportJobView stillOneError;
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(firstFile))) {
            var sheet = workbook.getSheetAt(0);
            int note = column(workbook, "errorReason");
            assertThat(sheet.getRow(2).getCell(note).getStringCellValue()).contains("country");
            assertThat(sheet.getRow(3).getCell(note).getStringCellValue()).contains("shortName");
            sheet.getRow(2).getCell(column(workbook, "country")).setCellValue("甲");
            stillOneError = resubmit(workbook);
        }
        assertThat(stillOneError.errorRows()).isOne();
        assertThat(stillOneError.preview())
                .allSatisfy(row -> assertThat(row.values()).doesNotContainKey("errorReason"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.manufacturer where name in (?,?)",
                                Integer.class,
                                maker,
                                maker + "二"))
                .isZero();
        byte[] regenerated = downloadErrors(stillOneError.id(), session);
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(regenerated))) {
            var sheet = workbook.getSheetAt(0);
            int note = column(workbook, "errorReason");
            assertThat((int) sheet.getRow(0).getLastCellNum()).isEqualTo(note + 1);
            assertThat(sheet.getRow(2).getCell(note)).isNull();
            assertThat(sheet.getRow(3).getCell(note).getStringCellValue()).contains("shortName");
            sheet.getRow(3).getCell(column(workbook, "shortName")).setCellValue("第二厂");
            var repaired = resubmit(workbook);
            assertThat(repaired.errorRows()).isZero();
            assertThat(commit(repaired).createdRows()).isEqualTo(2);
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select country from asset.manufacturer where name=?",
                                String.class,
                                maker))
                .isEqualTo("甲");
        assertThat(
                        authzJdbc.queryForObject(
                                "select short_name from asset.manufacturer where name=?",
                                String.class,
                                maker + "二"))
                .isEqualTo("第二厂");
    }

    private byte[] downloadErrors(UUID id, MockHttpSession importer) throws Exception {
        var context = SecurityContextHolder.getContext();
        try {
            return mockMvc.perform(get("/api/v1/imports/jobs/{id}/errors", id).session(importer))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray();
        } finally {
            SecurityContextHolder.setContext(context);
        }
    }

    private int column(XSSFWorkbook workbook, String key) {
        var header = workbook.getSheetAt(0).getRow(0);
        int found = -1;
        for (var cell : header) {
            if (key.equals(cell.getStringCellValue())) {
                assertThat(found).isEqualTo(-1);
                found = cell.getColumnIndex();
            }
        }
        assertThat(found).isNotNegative();
        return found;
    }

    private ImportJobView resubmit(XSSFWorkbook workbook) throws Exception {
        try (var buffer = new ByteArrayOutputStream()) {
            workbook.write(buffer);
            var file =
                    files.upload(
                            new MockMultipartFile(
                                    "file",
                                    "修正表.xlsx",
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                    buffer.toByteArray()),
                            "IMPORT");
            return imports.create(MAKERS, Map.of(), file.id(), List.of());
        }
    }

    @Test
    void classReadAloneCannotDownloadAnEditableModelTemplate() throws Exception {
        signIn("READ");
        assertThatThrownBy(() -> imports.template(MODELS, params)).isInstanceOf(BizException.class);
    }

    private int version(UUID id) {
        return authzJdbc.queryForObject(
                "select version from asset.manufacturer where id=?", Integer.class, id);
    }

    private Map<String, String> model(String number) {
        return new HashMap<>(
                Map.of("manufacturerName", maker, "modelNo", number, "classCode", leaf.toString()));
    }

    private ImportJobView commit(ImportJobView job) {
        assertThat(job.errorRows()).isZero();
        var result = imports.confirm(job.id(), job.version());
        assertThat(result.status()).isEqualTo("DONE");
        return result;
    }

    @SafeVarargs
    private final ImportJobView upload(
            String code, Map<String, Object> options, Map<String, String>... rows)
            throws Exception {
        try (var book =
                        new XSSFWorkbook(
                                new ByteArrayInputStream(imports.template(code, options)));
                var out = new ByteArrayOutputStream()) {
            var sheet = book.getSheetAt(0);
            var mapping = new HashMap<String, Integer>();
            for (var title : sheet.getRow(0))
                mapping.put(title.getStringCellValue(), title.getColumnIndex());
            for (int r = 0; r < rows.length; r++) {
                var data = sheet.createRow(r + 2);
                rows[r].forEach((k, v) -> data.createCell(mapping.get(k)).setCellValue(v));
            }
            book.write(out);
            var file =
                    files.upload(
                            new MockMultipartFile(
                                    "file",
                                    code + ".xlsx",
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                    out.toByteArray()),
                            "IMPORT");
            return imports.create(code, options, file.id(), List.of());
        }
    }

    private MockHttpSession signIn(String access) throws Exception {
        var users = createDemoUsers();
        var role = authorRoleId(users);
        for (var code :
                List.of(
                        "asset:model:edit",
                        "asset:class:view",
                        "asset:class:edit",
                        "sys:attr:edit",
                        "sys:attr:view",
                        "sys:attr:publish"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    code);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access);
        ClassificationCatalogFixtures.enable(authzJdbc, "D-A", "S-A");
        UUID parent = null;
        String path = "/";
        int level = 0;
        for (var id : List.of(UUID.randomUUID(), UUID.randomUUID(), leaf)) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'验收分类','D-A','S-A')",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString());
            parent = id;
        }
        var session = login(users.authorUsername(), users.authorPassword());
        if ("WRITE".equals(access)) publish(session);
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        return session;
    }

    private void publish(MockHttpSession session) throws Exception {
        var body = objectMapper.createObjectNode();
        body.put("code", "IMPORT_" + UUID.randomUUID().toString().replace("-", ""));
        body.put("name", "验收型号参数");
        body.put("targetKind", "EQUIP_CLASS");
        body.put("targetRef", leaf.toString());
        body.set(
                "definition",
                objectMapper.readTree(
                        """
            {"fields":[
              {"code":"power","name":"功率","type":"NUMBER","required":true,"importable":true,"min":0,"max":100},
              {"code":"series","name":"系列","type":"TEXT","required":true,"importable":true}
            ]}
            """));
        String response =
                mockMvc.perform(
                                post("/api/v1/attr/templates")
                                        .session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(body)))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        String version =
                objectMapper.readTree(response).path("versions").get(0).path("id").asString();
        mockMvc.perform(
                        post("/api/v1/attr/versions/{id}/actions/publish", version)
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content("{\"version\":0}"))
                .andExpect(status().isOk());
    }
}
