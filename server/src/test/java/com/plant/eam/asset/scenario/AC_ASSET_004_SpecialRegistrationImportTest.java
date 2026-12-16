package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.imports.api.ImportJobView;
import com.plant.eam.imports.app.ImportService;
import com.plant.eam.support.DemoIntegrationTest;
import java.io.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-004 / AC-ASSET-013：T09 同批回执、永久实物及独立登记版本")
class AC_ASSET_004_SpecialRegistrationImportTest extends AuthzScenarioSupport {
    private static final String CODE = "T09_SPECIAL_REGISTRATION";
    private static final AtomicInteger SEQUENCE = new AtomicInteger(9400000);
    @Autowired ImportService imports;
    @Autowired FileApi files;
    UUID actor, role, owner, classification, location, equipment, installation;
    String specialty, domain, kind, tag, code;
    Map<String, Object> maintenance, initial;

    @BeforeEach
    void fixture() throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        owner = organizationId(users.authorUserId());
        var token = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        domain = "D" + token;
        specialty = "S" + token;
        kind = "K" + token;
        tag = "P-" + token;
        classification = UUID.randomUUID();
        location = UUID.randomUUID();
        for (String permission :
                List.of("asset:equipment:edit", "asset:equipment:view", "asset:location:view")) {
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?) on conflict do nothing",
                    role,
                    permission);
        }
        for (String doc : List.of("EQUIPMENT", "ASSET_LOCATION")) {
            for (String access :
                    "EQUIPMENT".equals(doc) ? List.of("READ", "WRITE") : List.of("READ")) {
                authzJdbc.update(
                        """
                        insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,
                            specialty_scope,specialty_codes,domain_scope,domain_codes,version)
                        values(?,?,?,cast(? as varchar(40)[]),'ALL','SPECIFIED',
                            cast(? as varchar(32)[]),'SPECIFIED',cast(? as varchar(32)[]),0)
                        """,
                        UUID.randomUUID(),
                        role,
                        access,
                        "{" + doc + "}",
                        "{" + specialty + "}",
                        "{" + domain + "}");
            }
        }
        authzJdbc.update(
                """
                insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code)
                values(?,?,1,?,'登记分类',?,?)
                """,
                classification,
                "/" + classification + "/",
                classification.toString(),
                specialty,
                domain);
        UUID unit = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.location(id,path,depth,node_type,code,name,effective_owner_org_id)
                values(?,?,1,'UNIT',?,'登记装置',?)
                """,
                unit,
                "/" + unit + "/",
                "UNIT-" + token,
                owner);
        authzJdbc.update(
                """
                insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,
                                           effective_owner_org_id,unit_id)
                values(?,?,?,2,'TAG',?,?,'登记位号',?,?)
                """,
                location,
                unit,
                "/" + unit + "/" + location + "/",
                "LOC-" + token,
                tag,
                owner,
                unit);
        equipment = UUID.randomUUID();
        code = newCode();
        insertEquipment(equipment, code);
        installation = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.install_hist(id,equipment_id,location_id,installed_at)
                values(?,?,?,clock_timestamp())
                """,
                installation,
                equipment,
                location);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        actor =
                ((UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
        maintenance = Map.of("mode", "UPDATE", "kindCode", kind);
        initial = Map.of("mode", "INITIAL", "kindCode", kind, "batchCode", "TEST-" + token);
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-004 T09 首建只认同人同批 T07 创建回执；原行重传不重写")
    void initialReceiptAndReplay() throws Exception {
        var row =
                Map.of(
                        "tagNo",
                        tag,
                        "operation",
                        "CREATE",
                        "regCertNo",
                        "00123",
                        "lastInspectionDate",
                        "2024-01-31",
                        "inspectionCycleMonths",
                        "1");
        sameBatchReceipt(UUID.randomUUID(), (String) initial.get("batchCode"));
        assertThat(preview(initial, book(initial, row)).rowIssues())
                .anySatisfy(
                        issue -> {
                            assertThat(issue.rowNumber()).isEqualTo(3);
                            assertThat(issue.columnKey()).isEqualTo("tagNo");
                        });
        sameBatchReceipt(actor, (String) initial.get("batchCode"));
        var ready = preview(initial, book(initial, row));
        assertThat(ready.predictedCreated()).isOne();
        assertThat(confirm(ready).createdRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select reg_cert_no from asset.special_equipment_reg where equipment_id=?",
                                String.class,
                                equipment))
                .isEqualTo("00123");
        assertThat(
                        authzJdbc.queryForObject(
                                "select next_inspection_date from asset.special_equipment_reg where equipment_id=?",
                                LocalDate.class,
                                equipment))
                .isEqualTo(LocalDate.of(2024, 2, 29));
        var replay = confirm(preview(initial, book(initial, row)));
        assertThat(replay.replayedRows()).isOne();
        assertThat(replay.createdRows() + replay.updatedRows()).isZero();
        assertThat(equipmentVersion()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_registration_import_receipt where equipment_id=?",
                                Integer.class,
                                equipment))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action=?",
                                Integer.class,
                                equipment,
                                "asset.equipment.save-special-registration"))
                .isOne();
        // 即使同一实物拆下后又装回、父版本不变，也不是原建库安装。
        authzJdbc.update(
                "update asset.install_hist set removed_at=clock_timestamp() where id=?",
                installation);
        authzJdbc.update(
                """
                insert into asset.install_hist(equipment_id,location_id,installed_at)
                values(?,?,clock_timestamp())
                """,
                equipment,
                location);
        assertThat(preview(initial, book(initial, row)).errorRows()).isOne();
        assertThat(equipmentVersion()).isOne();
    }

    @Test
    @DisplayName("AC-ASSET-013 登记版本独立比较；停用写范围、旧表、附件及换泵均不走覆盖")
    void registrationVersionsAndAttachmentFailClosed() throws Exception {
        var create = maintenance("CREATE", 0, null, "初次");
        assertThat(confirm(preview(maintenance, book(maintenance, create))).createdRows()).isOne();

        var staleRegistration = maintenance("UPDATE", 1, 1, "假版本");
        assertThat(preview(maintenance, book(maintenance, staleRegistration)).rowIssues())
                .anySatisfy(i -> assertThat(i.columnKey()).isEqualTo("registrationVersion"));
        var withFile = maintenance("UPDATE", 1, 0, "不能假装绑定");
        withFile.put("inspectionReportFileName", "合成报告.pdf");
        assertThat(preview(maintenance, book(maintenance, withFile)).rowIssues())
                .anySatisfy(i -> assertThat(i.columnKey()).isEqualTo("inspectionReportFileName"));
        var latest = maintenance("UPDATE", 1, 0, "两版本都有效");
        assertThat(confirm(preview(maintenance, book(maintenance, latest))).updatedRows()).isOne();
        assertThat(registrationVersion()).isOne();
        assertThat(confirm(preview(maintenance, book(maintenance, latest))).replayedRows()).isOne();

        var waiting =
                preview(maintenance, book(maintenance, maintenance("UPDATE", 2, 1, "不能落到新泵")));
        assertThat(waiting.rowIssues()).isEmpty();
        authzJdbc.update(
                "update asset.install_hist set removed_at=clock_timestamp() where id=?",
                installation);
        authzJdbc.update(
                "update asset.equipment set location_id=null,tag_no=null where id=?", equipment);
        UUID replacement = UUID.randomUUID();
        insertEquipment(replacement, newCode());
        authzJdbc.update(
                """
                insert into asset.install_hist(equipment_id,location_id,installed_at)
                values(?,?,clock_timestamp())
                """,
                replacement,
                location);
        var failed = confirm(waiting);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.rowIssues()).anySatisfy(i -> assertThat(i.rowNumber()).isEqualTo(3));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                replacement))
                .isZero();
        assertThat(registrationVersion()).isOne();
    }

    @Test
    @DisplayName("AC-ASSET-013 SE_REG 复用完整模板校验；独立登记漂移和撤写权不进账")
    void templateAndAuthorizationDrift() throws Exception {
        UUID template = UUID.randomUUID(), version = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into sys.attr_template(id,code,name,target_kind,target_ref)
                values(?,?,'登记导入','SE_REG',?)
                """,
                template,
                template.toString(),
                kind);
        authzJdbc.update(
                """
                insert into sys.attr_template_version(id,template_id,version_no,status,definition)
                values(?,?,1,'PUBLISHED',
                    '{"fields":[{"code":"details","name":"配置字段","type":"TEXT","required":true,"importable":true}]}'::jsonb)
                """,
                version,
                template);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        var create = maintenance("CREATE", 0, null, "登记");
        assertThat(preview(maintenance, book(maintenance, create)).errorRows()).isOne();
        create.put("attr.details", "合成值");
        assertThat(confirm(preview(maintenance, book(maintenance, create))).createdRows()).isOne();
        var changed = maintenance("UPDATE", 1, 0, "不得覆盖");
        var waiting = preview(maintenance, book(maintenance, changed));
        assertThat(waiting.rowIssues()).isEmpty();
        authzJdbc.update(
                "update asset.special_equipment_reg set version=1 where equipment_id=?", equipment);
        var conflict = confirm(waiting);
        assertThat(conflict.status()).isEqualTo("FAILED");
        assertThat(conflict.rowIssues())
                .anySatisfy(i -> assertThat(i.columnKey()).isEqualTo("registrationVersion"));
        changed.put("registrationVersion", "1");
        var after = preview(maintenance, book(maintenance, changed));
        assertThat(after.rowIssues()).isEmpty();
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and access='WRITE'", role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        assertThat(confirm(after).status()).isEqualTo("FAILED");
        assertThat(equipmentVersion()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'details' from asset.special_equipment_reg where equipment_id=?",
                                String.class,
                                equipment))
                .isEqualTo("合成值");
    }

    private Map<String, String> maintenance(
            String action, int equipmentVersion, Integer regVersion, String cert) {
        var values =
                new LinkedHashMap<>(
                        Map.of(
                                "operation",
                                action,
                                "tagNo",
                                tag,
                                "equipCode",
                                code,
                                "equipmentVersion",
                                Integer.toString(equipmentVersion),
                                "regCertNo",
                                cert));
        if (regVersion != null) values.put("registrationVersion", regVersion.toString());
        return values;
    }

    private void sameBatchReceipt(UUID ownerId, String batch) {
        authzJdbc.update(
                """
                insert into asset.equipment_import_receipt(
                    created_by,job_id,source_sha256,sheet_index,sheet_name,row_no,row_sha256,batch_code,
                    tag_no,equipment_id,equip_code,location_id,installation_id,written_version,action)
                values(?,?,repeat('a',64),0,'合成T07',3,repeat('b',64),?,?,?,?,?,?,0,'CREATED')
                """,
                ownerId,
                UUID.randomUUID(),
                batch,
                tag,
                equipment,
                code,
                location,
                installation);
    }

    private void insertEquipment(UUID id, String physicalCode) {
        authzJdbc.update(
                """
                insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,
                                            use_status,location_id,tag_no,owner_org_id,
                                            special_equipment,se_kind_code)
                values(?,?,'登记设备',?,?,?,'RUNNING',?,?,?,true,?)
                """,
                id,
                physicalCode,
                classification,
                specialty,
                domain,
                location,
                tag,
                owner,
                kind);
    }

    private static String newCode() {
        return "EQ" + SEQUENCE.incrementAndGet();
    }

    private int equipmentVersion() {
        return authzJdbc.queryForObject(
                "select version from asset.equipment where id=?", Integer.class, equipment);
    }

    private int registrationVersion() {
        return authzJdbc.queryForObject(
                "select version from asset.special_equipment_reg where equipment_id=?",
                Integer.class,
                equipment);
    }

    @SafeVarargs
    private byte[] book(Map<String, Object> params, Map<String, String>... data) throws Exception {
        try (var workbook =
                        new XSSFWorkbook(new ByteArrayInputStream(imports.template(CODE, params)));
                var bytes = new ByteArrayOutputStream()) {
            var sheet = workbook.getSheetAt(0);
            int next = 2;
            for (var values : data) {
                var row = sheet.createRow(next++);
                for (var col : sheet.getRow(0)) {
                    String value = values.get(col.getStringCellValue());
                    if (value != null) row.createCell(col.getColumnIndex()).setCellValue(value);
                }
            }
            workbook.write(bytes);
            return bytes.toByteArray();
        }
    }

    private ImportJobView preview(Map<String, Object> params, byte[] data) {
        var file =
                files.upload(
                        new MockMultipartFile(
                                "file",
                                UUID.randomUUID() + ".xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                data),
                        "IMPORT");
        return imports.create(CODE, params, file.id(), List.of());
    }

    private ImportJobView confirm(ImportJobView job) {
        return imports.confirm(job.id(), job.version());
    }
}
