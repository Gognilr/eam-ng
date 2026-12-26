package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.support.EquipmentReviewSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.imports.api.ImportJobView;
import com.plant.eam.imports.app.ImportService;
import com.plant.eam.support.DemoIntegrationTest;
import java.io.*;
import java.util.*;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-004 设备台账分批导入，真实 Excel / PG，非现场容量验收")
class AC_ASSET_004_EquipmentImportTest extends EquipmentReviewSupport {
    @Autowired ImportService imports;
    @Autowired FileApi files;
    UUID leaf, maker, model, location, importRole;
    String tag;
    Map<String, Object> initial, update;

    @BeforeEach
    void prepare() throws Exception {
        var users = createDemoUsers();
        var role = authorRoleId(users);
        importRole = role;
        UUID owner = organizationId(users.authorUserId());
        String token = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        String domain = "D" + token, specialty = "S" + token;
        for (var permission :
                List.of(
                        "asset:equipment:edit",
                        "asset:equipment:view",
                        "asset:location:view",
                        "asset:class:view",
                        "sys:org:view"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?) on conflict do nothing",
                    role,
                    permission);
        for (String type : List.of("EQUIPMENT", "ASSET_CLASS", "ASSET_LOCATION", "ORG_UNIT"))
            for (String access :
                    "EQUIPMENT".equals(type) ? List.of("READ", "WRITE") : List.of("READ"))
                authzJdbc.update(
                        """
                  insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version)
                  values(?,?,?,cast(? as varchar(40)[]),'ALL','SPECIFIED',cast(? as varchar(32)[]),'SPECIFIED',cast(? as varchar(32)[]),0)
                  """,
                        UUID.randomUUID(),
                        role,
                        access,
                        "{" + type + "}",
                        "{" + specialty + "}",
                        "{" + domain + "}");
        authzJdbc.update("insert into asset.asset_domain(code,name) values(?,'导入域')", domain);
        authzJdbc.update(
                "insert into sys.cfg_dict_item(type_code,code,name) values('SPECIALTY',?,'导入专业')",
                specialty);
        leaf = UUID.randomUUID();
        UUID parent = null;
        String path = "/";
        int level = 0;
        for (UUID id : List.of(UUID.randomUUID(), UUID.randomUUID(), leaf)) {
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,domain_code,specialty_code) values(?,?,?,?,?,'导入分类',?,?)",
                    id,
                    parent,
                    path,
                    ++level,
                    id.toString(),
                    domain,
                    specialty);
            parent = id;
        }
        maker = UUID.randomUUID();
        model = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)", maker, maker.toString());
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id) values(?,?,?,?)",
                model,
                maker,
                model.toString(),
                leaf);
        var template = UUID.randomUUID();
        var version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref) values(?,?,'导入模板','EQUIP_CLASS',?)",
                template,
                template.toString(),
                leaf.toString());
        authzJdbc.update(
                """
            insert into sys.attr_template_version(id,template_id,version_no,status,definition)
            values(?,?,1,'PUBLISHED','{"fields":[{"code":"label","name":"说明","type":"TEXT","required":true,"importable":true}],"subtables":[],"recordTypes":[]}'::jsonb)
            """,
                version,
                template);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        UUID unit = UUID.randomUUID();
        location = UUID.randomUUID();
        tag = "P-" + token;
        authzJdbc.update(
                "insert into asset.location(id,path,depth,node_type,code,name,effective_owner_org_id) values(?,?,1,'UNIT',?,'导入装置',?)",
                unit,
                "/" + unit + "/",
                "UNIT-" + token,
                owner);
        authzJdbc.update(
                """
            insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id,unit_id)
            values(?,?,?,2,'TAG',?,?,'导入位号',?,?)
            """,
                location,
                unit,
                "/" + unit + "/" + location + "/",
                "LOC-" + token,
                tag,
                owner,
                unit);
        try (var input =
                getClass().getResourceAsStream("/db/seed/default/config/number-rules.json")) {
            for (var rule : objectMapper.readTree(input))
                if ("ASSET_EQUIP_CODE".equals(rule.path("code").asText()))
                    authzJdbc.update(
                            "insert into sys.cfg_number_rule(code,name,segments,enabled) values(?,?,cast(? as jsonb),true) on conflict(code) do nothing",
                            rule.get("code").asText(),
                            rule.get("name").asText(),
                            rule.get("content").get("segments").toString());
        }
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        initial =
                Map.of("classId", leaf.toString(), "mode", "INITIAL", "batchCode", "BOOK-" + token);
        update = Map.of("classId", leaf.toString(), "mode", "UPDATE");
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-004 只对可见数据页建账；隐藏与深度隐藏的归档页仍受全工作簿内容检查")
    void importsOnlyVisibleSheetsWithoutSkippingWholeWorkbookChecks() throws Exception {
        var source = book(initial, List.of(newRow()));
        byte[] safeArchive;
        byte[] archiveWithFormula;
        try (var wb = new XSSFWorkbook(new ByteArrayInputStream(source));
                var bytes = new ByteArrayOutputStream()) {
            for (var visibility : List.of(SheetVisibility.HIDDEN, SheetVisibility.VERY_HIDDEN)) {
                var archived = wb.cloneSheet(0);
                int index = wb.getSheetIndex(archived);
                wb.setSheetName(index, "归档-" + visibility.name());
                wb.setSheetVisibility(index, visibility);
            }
            wb.write(bytes);
            safeArchive = bytes.toByteArray();
            bytes.reset();
            // 公式只是普通加法，占用归档页一个单元格，不执行。不能用隐藏规避原整簿检查。
            wb.getSheet("归档-VERY_HIDDEN").getRow(2).getCell(0).setCellFormula("1+1");
            wb.write(bytes);
            archiveWithFormula = bytes.toByteArray();
        }
        var checked = preview(initial, safeArchive);
        assertThat(checked.errorRows()).isZero();
        assertThat(checked.totalRows()).isOne();
        assertThat(checked.predictedCreated()).isOne();
        assertThat(checked.preview())
                .singleElement()
                .satisfies(
                        row -> {
                            assertThat(row.sheetName()).isEqualTo("data");
                            assertThat(row.rowNumber()).isEqualTo(3);
                        });
        var receipt = confirm(checked);
        assertThat(receipt.status()).isEqualTo("DONE");
        assertThat(receipt.createdRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where class_id=?",
                                Long.class,
                                leaf))
                .isOne();
        assertThatThrownBy(() -> preview(initial, archiveWithFormula))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("工作簿");
    }

    @Test
    @DisplayName("AC-ASSET-004 原批重传只读回执；无编码、换批冒用、过期版本和状态改写均拒绝")
    void replayAndVersionedUpdate() throws Exception {
        byte[] data = book(initial, List.of(newRow()));
        var preview = preview(initial, data);
        assertThat(preview.rowIssues()).isEmpty();
        assertThat(preview.predictedCreated()).isOne();
        var done = confirm(preview);
        assertThat(done.status()).isEqualTo("DONE");
        String code =
                authzJdbc.queryForObject(
                        "select equip_code from asset.equipment where location_id=?",
                        String.class,
                        location);
        try (var out =
                new XSSFWorkbook(
                        new ByteArrayInputStream(
                                files.content(done.resultFileId(), false).content()))) {
            var result = out.getSheetAt(0);
            var receipt = new HashMap<String, String>();
            var formatter = new org.apache.poi.ss.usermodel.DataFormatter();
            for (var column : result.getRow(0))
                receipt.put(
                        column.getStringCellValue(),
                        formatter.formatCellValue(
                                result.getRow(1).getCell(column.getColumnIndex())));
            assertThat(receipt)
                    .containsEntry("equipCode", code)
                    .containsEntry("tagNo", tag)
                    .containsEntry("version", "0")
                    .containsEntry("action", "CREATED");
        }
        var replay = confirm(preview(initial, data));
        assertThat(replay.replayedRows()).isOne();
        assertThat(replay.updatedRows() + replay.createdRows()).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where location_id=?",
                                Integer.class,
                                location))
                .isOne();
        var another = new HashMap<>(initial);
        another.put("batchCode", "WRONG");
        assertThat(preview(another, data).errorRows()).isOne();
        Map<String, String> valid =
                Map.of("tagNo", tag, "equipCode", code, "version", "0", "name", "核对后改名");
        var old = new HashMap<>(valid);
        old.remove("equipCode");
        assertThat(preview(update, book(update, List.of(old))).errorRows()).isOne();
        var illegal = new HashMap<>(valid);
        illegal.put("useStatus", "RUNNING");
        assertThat(preview(update, book(update, List.of(illegal))).errorRows()).isOne();
        var revised = book(update, List.of(valid));
        var write = confirm(preview(update, revised));
        assertThat(write.status()).isEqualTo("DONE");
        assertThat(write.updatedRows()).isOne();
        assertThat(confirm(preview(update, revised)).replayedRows()).isOne();
        assertThat(preview(initial, data).errorRows()).isOne();
        var stale = new HashMap<>(valid);
        stale.put("name", "旧表");
        assertThat(preview(update, book(update, List.of(stale))).errorRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select name from asset.equipment where location_id=?",
                                String.class,
                                location))
                .isEqualTo("核对后改名");
    }

    @Test
    @DisplayName("AC-ASSET-004 全文件查重、旧模板拒绝、预览后安装记录换代导致整批回滚并生成行错误")
    void duplicatesAndInstallDrift() throws Exception {
        var duplicate = preview(initial, book(initial, List.of(newRow(), newRow())));
        assertThat(duplicate.errorRows()).isEqualTo(2);
        assertThat(duplicate.availableActions()).isEmpty();
        assertThatThrownBy(() -> confirm(duplicate)).isInstanceOf(BizException.class);
        byte[] data = book(initial, List.of(newRow()));
        assertThatThrownBy(() -> preview(update, data)).isInstanceOf(BizException.class);
        assertThat(confirm(preview(initial, data)).createdRows()).isOne();
        String code =
                authzJdbc.queryForObject(
                        "select equip_code from asset.equipment where location_id=?",
                        String.class,
                        location);
        var waiting =
                preview(
                        update,
                        book(
                                update,
                                List.of(
                                        Map.of(
                                                "tagNo",
                                                tag,
                                                "equipCode",
                                                code,
                                                "version",
                                                "0",
                                                "name",
                                                "不应生效"))));
        assertThat(waiting.rowIssues()).isEmpty();
        authzJdbc.update(
                "update asset.install_hist set removed_at=clock_timestamp() where location_id=? and removed_at is null",
                location);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id, location_id, installed_at) select id,location_id,clock_timestamp() from asset.equipment where location_id=?",
                location);
        var failed = confirm(waiting);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.failedRows()).isOne();
        assertThat(failed.errorFileId()).isNotNull();
        assertThat(failed.rowIssues().getFirst().rowNumber()).isEqualTo(3);
        assertThat(preview(initial, data).errorRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select name from asset.equipment where location_id=?",
                                String.class,
                                location))
                .isEqualTo("首建泵");
    }

    @Test
    @DisplayName("AC-ASSET-004 换装后原文件重传提示原映射及差异，不覆盖接替设备")
    void originalMappingAfterReplacement() throws Exception {
        UUID alternateLocation = addSecondLocation(tag + "-B");
        var second = new HashMap<>(newRow());
        second.put("tagNo", tag + "-B");
        second.put("name", "接替泵");
        var data = book(initial, List.of(newRow()));
        var firstJob = confirm(preview(initial, data));
        assertThat(firstJob.createdRows()).isOne();
        assertThat(confirm(preview(initial, book(initial, List.of(second)))).createdRows()).isOne();
        var original =
                authzJdbc.queryForObject(
                        "select equip_code from asset.equipment where location_id=?",
                        String.class,
                        location);
        var replacement =
                authzJdbc.queryForObject(
                        "select equip_code from asset.equipment where location_id=?",
                        String.class,
                        alternateLocation);
        // 直接布置换装后的虚构库，不把夹具当作审批或两台设备换装的事务验收。
        var at =
                authzJdbc.queryForObject(
                        "select clock_timestamp()", java.time.OffsetDateTime.class);
        authzJdbc.update(
                "update asset.install_hist set removed_at=? where location_id in (?,?) and removed_at is null",
                at,
                location,
                alternateLocation);
        authzJdbc.update(
                "update asset.equipment set location_id=null,tag_no=null,unit_id=null,version=version+1 where equip_code=?",
                original);
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no=?,version=version+1 where equip_code=?",
                location,
                tag,
                replacement);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) select id,location_id,? from asset.equipment where equip_code=?",
                at,
                replacement);
        var before =
                authzJdbc.queryForList(
                        "select id,version,name,location_id from asset.equipment where equip_code in (?,?) order by id",
                        original,
                        replacement);
        var replay = preview(initial, data);
        assertThat(replay.errorRows()).isOne();
        assertThat(replay.availableActions()).isEmpty();
        assertThatThrownBy(() -> confirm(replay)).isInstanceOf(BizException.class);
        assertThat(
                        authzJdbc.queryForList(
                                "select id,version,name,location_id from asset.equipment where equip_code in (?,?) order by id",
                                original,
                                replacement))
                .isEqualTo(before);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where location_id=?",
                                Integer.class,
                                location))
                .isEqualTo(2);
        assertThat(replay.rowIssues().getFirst().message())
                .contains(tag, original, "变动")
                .doesNotContain(replacement);
        assertThat(replay.rowIssues().getFirst().message())
                .contains("原回执", "版本 0", "已换装", "已拆下", "设备变动申请", "重新预校验");
        var resaved = preview(initial, book(initial, List.of(newRow(), second)));
        assertThat(resaved.rowIssues().getFirst().message())
                .contains(tag, original, "已换装")
                .doesNotContain(replacement);
        assertThat(imports.job(replay.id()).rowIssues().getFirst().message())
                .contains(tag, original);
        assertThat(
                        authzJdbc.queryForObject(
                                "select message from sys.imp_error where job_id=?",
                                String.class,
                                replay.id()))
                .doesNotContain(original, replacement);
        assertThat(imports.errors(replay.id()).content()).isNotEmpty();
        assertThat(files.content(firstJob.resultFileId(), false).content()).isNotEmpty();
        // 单独让接替泵移出范围，原设备和原位号仍可见。维护行没有同源成功回执。
        var maintenance = preview(update, maintenance(original, "0"));
        assertThat(maintenance.rowIssues().getFirst().message())
                .contains(original, "已换装")
                .doesNotContain(replacement);
        authzJdbc.update(
                "update asset.equipment set domain_code='OTHER' where equip_code=?", replacement);
        assertHidden(maintenance, original);
        assertThat(imports.job(maintenance.id()).rowIssues().getFirst().message())
                .doesNotContain(replacement, "已换装", "已拆下");
        authzJdbc.update(
                "update asset.equipment set domain_code=(select domain_code from asset.equip_class where id=?) where equip_code=?",
                leaf,
                replacement);
        assertThat(imports.job(maintenance.id()).rowIssues().getFirst().message())
                .contains(original, "已换装");
        authzJdbc.update(
                "update sys.auth_scope_rule set enabled=false where role_id=? and 'EQUIPMENT'=any(doc_types)",
                importRole);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        var hidden = imports.job(replay.id());
        assertThat(hidden.preview()).isEmpty();
        assertThat(hidden.rowIssues().getFirst().message())
                .doesNotContain(tag, original, replacement);
        assertThat(hidden.errorFileId()).isNull();
        assertThat(imports.job(firstJob.id()).resultFileId()).isNull();
        assertThatThrownBy(() -> imports.errors(replay.id())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> files.content(replay.errorFileId(), false))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> files.content(firstJob.resultFileId(), false))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-004 Q-670 维护表预览后调拨，失败回执重查当前位号和版本，原表不覆盖")
    void transferAfterPreview() throws Exception {
        var next = addSecondLocation(tag + "-B");
        var source = book(initial, List.of(newRow()));
        assertThat(confirm(preview(initial, source)).createdRows()).isOne();
        var code = codeAtTag();
        var waiting = preview(update, maintenance(code, "0"));
        assertThat(waiting.errorRows()).isZero();
        // 仅布置同属地调拨后的虚构数据，审批和变动本身不在本场景中。
        var at =
                authzJdbc.queryForObject(
                        "select clock_timestamp()", java.time.OffsetDateTime.class);
        authzJdbc.update(
                "update asset.install_hist set removed_at=? where location_id=? and removed_at is null",
                at,
                location);
        authzJdbc.update(
                "update asset.equipment set location_id=?,tag_no=?,version=version+1 where equip_code=?",
                next,
                tag + "-B",
                code);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) select id,location_id,? from asset.equipment where equip_code=?",
                at,
                code);
        var failed = confirm(waiting);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.failedRows()).isOne();
        assertThat(failed.updatedRows()).isZero();
        assertThat(failed.availableActions()).isEmpty();
        var issue = failed.rowIssues().getFirst();
        assertThat(issue.sheetName()).isEqualTo("data");
        assertThat(issue.rowNumber()).isEqualTo(3);
        assertThat(issue.message())
                .contains(
                        "原表",
                        code,
                        "位号 " + tag,
                        "版本 0",
                        "现位号 " + tag + "-B",
                        "当前版本 1",
                        "设备变动申请",
                        "重新预校验");
        assertThat(errorReason(failed, 3)).contains("设备变动申请").doesNotContain(tag + "-B", "当前版本 1");
        assertThat(
                        authzJdbc.queryForMap(
                                "select name,version,location_id from asset.equipment where equip_code=?",
                                code))
                .containsEntry("name", "首建泵")
                .containsEntry("version", 1)
                .containsEntry("location_id", next);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where location_id=? and removed_at is null",
                                Integer.class,
                                next))
                .isOne();
        assertThat(preview(initial, source).rowIssues().getFirst().message())
                .contains("原回执", code, "现位号 " + tag + "-B");
        revokeEquipment();
        assertHidden(failed, code);
    }

    @Test
    @DisplayName("AC-ASSET-004 Q-670 旧版本仅在线对照，撤权后复看、错误下载和原文件号均遮蔽")
    void liveVersionAndRevocation() throws Exception {
        var source = book(initial, List.of(newRow()));
        assertThat(confirm(preview(initial, source)).createdRows()).isOne();
        var code = codeAtTag();
        authzJdbc.update("update asset.equipment set version=8 where equip_code=?", code);
        var stale = preview(update, maintenance(code, "0"));
        assertThat(stale.errorRows()).isOne();
        assertThat(stale.availableActions()).isEmpty();
        assertThatThrownBy(() -> confirm(stale)).isInstanceOf(BizException.class);
        assertThat(stale.rowIssues().getFirst().message())
                .contains("原表", tag, code, "版本 0", "当前版本 8", "重新下载", "重新预校验");
        assertThat(preview(initial, source).rowIssues().getFirst().message())
                .contains("原回执", code, "版本 0", "当前版本 8");
        assertThat(
                        authzJdbc.queryForObject(
                                "select message from sys.imp_error where job_id=?",
                                String.class,
                                stale.id()))
                .doesNotContain("8", code, tag);
        assertThat(errorReason(stale, 3)).contains("重新预校验").doesNotContain("8", code, tag);
        authzJdbc.update("update asset.equipment set version=9 where equip_code=?", code);
        assertThat(imports.job(stale.id()).rowIssues().getFirst().message())
                .contains("当前版本 9")
                .doesNotContain("当前版本 8");
        var missing = preview(update, maintenance("EQ9999999", "0"));
        revokeEquipment();
        assertHidden(stale, code);
        assertThat(preview(update, maintenance(code, "0")).rowIssues())
                .isEqualTo(missing.rowIssues());
    }

    @Test
    @DisplayName("AC-ASSET-004 AC-IMP-002 Q-670 前百行外的错误独立定位，不能套用预览内另一行")
    void conflictOutsidePreview() throws Exception {
        var rows = new ArrayList<Map<String, String>>();
        // 前 100 行均通过，唯一错误在预览之外。
        var data = new ArrayList<Map<String, String>>();
        for (int i = 0; i < 100; i++) {
            var other = tag + "-" + i;
            addSecondLocation(other);
            var item = new HashMap<>(newRow());
            item.put("tagNo", other);
            data.add(item);
        }
        data.add(newRow());
        assertThat(confirm(preview(initial, book(initial, data))).createdRows()).isEqualTo(101);
        var code = codeAtTag();
        for (var item : data) {
            var other = item.get("tagNo");
            if (other.equals(tag)) continue;
            var id =
                    authzJdbc.queryForObject(
                            "select equip_code from asset.equipment where tag_no=?",
                            String.class,
                            other);
            rows.add(Map.of("tagNo", other, "equipCode", id, "version", "0", "name", "资料核对"));
        }
        rows.add(Map.of("tagNo", tag, "equipCode", code, "version", "7", "name", "不应写入"));
        var stale = preview(update, book(update, rows));
        assertThat(stale.preview()).hasSize(100);
        assertThat(stale.predictedUpdated()).isEqualTo(100);
        assertThat(stale.rowIssues()).hasSize(1);
        assertThat(stale.rowIssues().getFirst().rowNumber()).isEqualTo(103);
        assertThat(stale.rowIssues().getFirst().message())
                .contains("原表", tag, code, "版本 7", "当前版本 0");
        assertThat(errorReason(stale, 103)).contains("重新预校验").doesNotContain("当前版本 0");
        revokeEquipment();
        assertHidden(stale, code);
    }

    private String codeAtTag() {
        return authzJdbc.queryForObject(
                "select equip_code from asset.equipment where location_id=?",
                String.class,
                location);
    }

    private byte[] maintenance(String code, String version) throws Exception {
        return book(
                update,
                List.of(
                        Map.of(
                                "tagNo",
                                tag,
                                "equipCode",
                                code,
                                "version",
                                version,
                                "name",
                                "不应写入")));
    }

    private String errorReason(ImportJobView job, int number) throws IOException {
        try (var book =
                new XSSFWorkbook(new ByteArrayInputStream(imports.errors(job.id()).content()))) {
            var row = book.getSheet("data").getRow(number - 1);
            return row.getCell(row.getLastCellNum() - 1).getStringCellValue();
        }
    }

    private void revokeEquipment() {
        authzJdbc.update(
                "update sys.auth_scope_rule set enabled=false where role_id=? and 'EQUIPMENT'=any(doc_types)",
                importRole);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
    }

    private void assertHidden(ImportJobView job, String code) {
        var hidden = imports.job(job.id());
        assertThat(hidden.preview()).isEmpty();
        assertThat(hidden.errorFileId()).isNull();
        assertThat(hidden.rowIssues().getFirst().message())
                .contains("核对")
                .doesNotContain(code, tag, "当前版本");
        assertThatThrownBy(() -> imports.errors(job.id())).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> files.content(job.errorFileId(), false))
                .isInstanceOf(BizException.class);
    }

    private UUID addSecondLocation(String alternateTag) {
        UUID alternateLocation = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id,unit_id)
                select ?,parent_id,replace(path,cast(id as text),cast(? as text)),
                    depth,node_type,?,?,'第二个导入位号',effective_owner_org_id,unit_id
                from asset.location where id=?
                """,
                alternateLocation,
                alternateLocation,
                "LOC-" + alternateTag,
                alternateTag,
                location);
        return alternateLocation;
    }

    @Test
    @DisplayName("AC-ASSET-004 预校验识别按写入规则去掉首尾空白后的重复出厂编号")
    void initialPreviewDetectsDuplicateNormalizedSerial() throws Exception {
        String alternateTag = tag + "-B";
        addSecondLocation(alternateTag);
        var firstRow = new HashMap<>(newRow());
        firstRow.put("serialNo", "SAMPLE-001");
        var otherRow = new HashMap<>(newRow());
        otherRow.put("tagNo", alternateTag);
        otherRow.put("serialNo", " SAMPLE-001 ");

        var job = preview(initial, book(initial, List.of(firstRow, otherRow)));
        assertThat(job.totalRows()).isEqualTo(2);
        assertThat(job.errorRows()).isEqualTo(2);
        assertThat(job.predictedCreated()).isZero();
        assertThat(job.rowIssues())
                .extracting(ImportJobView.RowIssue::rowNumber)
                .containsExactly(3, 4);
        assertThat(job.availableActions()).isEmpty();
        assertThatThrownBy(() -> confirm(job)).isInstanceOf(BizException.class);
        try (var xlsx =
                new XSSFWorkbook(
                        new ByteArrayInputStream(
                                files.content(job.errorFileId(), false).content()))) {
            var sheet = xlsx.getSheetAt(0);
            int reason = sheet.getRow(0).getLastCellNum() - 1;
            assertThat(sheet.getRow(0).getCell(reason).getStringCellValue())
                    .isEqualTo("errorReason");
            assertThat(sheet.getRow(2).getCell(reason).getStringCellValue()).contains("重复业务标识");
            assertThat(sheet.getRow(3).getCell(reason).getStringCellValue()).contains("重复业务标识");
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where class_id=?",
                                Integer.class,
                                leaf))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_import_receipt where job_id=?",
                                Integer.class,
                                job.id()))
                .isZero();

        otherRow.put("serialNo", "sample-001");
        var distinct = preview(initial, book(initial, List.of(firstRow, otherRow)));
        assertThat(distinct.errorRows()).isZero();
        assertThat(distinct.predictedCreated()).isEqualTo(2);
    }

    private Map<String, String> newRow() {
        return Map.of(
                "tagNo",
                tag,
                "name",
                "首建泵",
                "manufacturerName",
                maker.toString(),
                "modelName",
                model.toString(),
                "useStatus",
                "STANDBY",
                "techStatus",
                "GOOD",
                "specialEquipment",
                "false",
                "attr.label",
                "标签");
    }

    private byte[] book(Map<String, Object> params, List<Map<String, String>> data)
            throws Exception {
        try (var workbook =
                        new XSSFWorkbook(
                                new ByteArrayInputStream(
                                        imports.template("T07_EQUIPMENT", params)));
                var bytes = new ByteArrayOutputStream()) {
            var sheet = workbook.getSheetAt(0);
            int index = 2;
            for (var values : data) {
                var row = sheet.createRow(index++);
                for (var column : sheet.getRow(0)) {
                    String value = values.get(column.getStringCellValue());
                    if (value != null) row.createCell(column.getColumnIndex()).setCellValue(value);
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
        return imports.create("T07_EQUIPMENT", params, file.id(), List.of());
    }

    private ImportJobView confirm(ImportJobView job) throws Exception {
        if (job.errorRows() == 0
                && job.predictedCreated() > 0
                && job.availableActions().stream()
                        .anyMatch(a -> "submit-review".equals(a.code()))) {
            prepareReview();
            assertThatThrownBy(() -> imports.confirm(job.id(), job.version()))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("ASSET-032");
            assertThat(imports.job(job.id()).status()).isEqualTo("VALIDATED");
            var requests = imports.submitMasterReview(job.id(), job.version());
            assertThat(requests).hasSize(1);
            confirmReview(requests.getFirst());
        }
        return imports.confirm(job.id(), job.version());
    }

    @Test
    @DisplayName("AC-ASSET-004 Excel 数字参数先按原始数值校验，不能无声舍入后入库")
    void originalNumericCellMustReachTemplatePrecisionValidation() throws Exception {
        authzJdbc.update(
                """
                update sys.attr_template_version v
                set definition = jsonb_set(v.definition, '{fields}',
                    (v.definition->'fields') || cast(? as jsonb))
                from sys.attr_template t
                where v.id=t.current_version_id and t.target_ref=?
                """,
                """
                [{"code":"capacity","name":"试验容量","type":"NUMBER","precision":2,"importable":true}]
                """,
                leaf.toString());

        var overPrecision = preview(initial, bookWithNumericCapacity("12.3400000000000001"));
        assertThat(overPrecision.errorRows()).isOne();
        assertThat(overPrecision.rowIssues())
                .singleElement()
                .satisfies(
                        issue -> {
                            assertThat(issue.columnKey()).isEqualTo("attr.capacity");
                            assertThat(issue.rowNumber()).isEqualTo(3);
                        });
        assertThat(overPrecision.availableActions()).isEmpty();
        assertThatThrownBy(() -> confirm(overPrecision)).isInstanceOf(BizException.class);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment where location_id=?",
                                Integer.class,
                                location))
                .isZero();

        var valid = preview(initial, bookWithNumericCapacity("12.3400"));
        assertThat(valid.rowIssues()).isEmpty();
        assertThat(confirm(valid).createdRows()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select cast(attrs->>'capacity' as numeric) from asset.equipment where location_id=?",
                                java.math.BigDecimal.class,
                                location))
                .isEqualByComparingTo("12.34");
    }

    private byte[] bookWithNumericCapacity(String originalValue) throws Exception {
        byte[] standard = book(initial, List.of(newRow()));
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(standard));
                var out = new ByteArrayOutputStream()) {
            var sheet = workbook.getSheetAt(0);
            for (var header : sheet.getRow(0)) {
                if (!"attr.capacity".equals(header.getStringCellValue())) continue;
                var cell = sheet.getRow(2).createCell(header.getColumnIndex());
                // 模拟系统按十进制数值导出的合法 XLSX 单元格，不用 Java double 创建夹具。
                cell.setCellValue(12.34);
                cell.getCTCell().setV(originalValue);
                workbook.write(out);
                return out.toByteArray();
            }
            throw new AssertionError("设备模板未生成容量列");
        }
    }
}
