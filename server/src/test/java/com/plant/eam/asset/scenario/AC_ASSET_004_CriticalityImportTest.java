package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.file.api.FileApi;
import com.plant.eam.imports.api.ImportJobView;
import com.plant.eam.imports.app.ImportService;
import com.plant.eam.support.DemoIntegrationTest;
import java.io.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.*;

@DemoIntegrationTest
@DisplayName("AC-ASSET-004 / AC-ASSET-006：T12 实物、评估模型、来源回执及确认事务")
class AC_ASSET_004_CriticalityImportTest extends AuthzScenarioSupport {
    private static final String CODE = "T12_CRITICALITY";
    private static final AtomicInteger SEQUENCE = new AtomicInteger(9700000);
    @Autowired ImportService imports;
    @Autowired FileApi files;
    private static final String MODEL = "asset.criticality.model";
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    @Autowired com.plant.eam.asset.api.CriticalityAssessmentApi history;
    LocalDate today;
    String employee;
    UUID assessor;
    UUID actor, role, owner, classification, location, equipment, installation;
    String specialty, domain, tag, code;
    Map<String, Object> maintenance, initial;

    @BeforeEach
    void fixture() throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        owner = organizationId(users.authorUserId());
        var token = UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        domain = "D" + token;
        specialty = "S" + token;
        today = LocalDate.ofInstant(clock.instant(), SHANGHAI);
        assessor = personId(users.approverUserId());
        employee =
                authzJdbc.queryForObject(
                        "select emp_no from sys.org_person where id=?", String.class, assessor);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version) values(?,?,'READ',ARRAY['ORG_PERSON']::varchar(40)[],'ALL','ALL','ALL',0)",
                UUID.randomUUID(),
                role);
        tag = "P-" + token;
        classification = UUID.randomUUID();
        location = UUID.randomUUID();
        for (String permission :
                List.of(
                        "asset:criticality:edit",
                        "sys:person:view",
                        "asset:equipment:view",
                        "asset:location:view")) {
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
        UUID parent = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID node = level == 3 ? classification : UUID.randomUUID();
            path += node + "/";
            authzJdbc.update(
                    """
             insert into asset.equip_class(id,parent_id,path,level,code,name,specialty_code,domain_code,force_criticality)
             values(?,?,?,?,?,'评估分类',?,?,?)
             """,
                    node,
                    parent,
                    path,
                    level,
                    node.toString(),
                    specialty,
                    domain,
                    level == 1 ? "A" : null);
            parent = node;
        }
        UUID unit = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.location(id,path,depth,node_type,code,name,effective_owner_org_id)
                values(?,?,1,'UNIT',?,'评估装置',?)
                """,
                unit,
                "/" + unit + "/",
                "UNIT-" + token,
                owner);
        authzJdbc.update(
                """
                insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,
                                           effective_owner_org_id,unit_id)
                values(?,?,?,2,'TAG',?,?,'评估位号',?,?)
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
        maintenance = Map.of("mode", "UPDATE");
        initial = Map.of("mode", "INITIAL", "batchCode", "TEST-" + token);
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    private Map<String, String> update(int version, LocalDate date) {
        var values =
                new LinkedHashMap<>(
                        Map.of(
                                "equipCode",
                                code,
                                "tagNo",
                                tag,
                                "equipmentVersion",
                                "" + version,
                                "sScore",
                                "1",
                                "eScore",
                                "1",
                                "pScore",
                                "5",
                                "mScore",
                                "3",
                                "fScore",
                                "1",
                                "assessorEmpNo",
                                employee,
                                "assessmentDate",
                                date.toString()));
        return values;
    }

    private ImportJobView ready(Map<String, String> row) throws Exception {
        var result = preview(maintenance, book(maintenance, row));
        assertThat(result.rowIssues()).isEmpty();
        assertThat(result.preview()).hasSize(1);
        assertThat(result.predictedCreated()).isOne();
        return result;
    }

    @Test
    @DisplayName("AC-ASSET-004 / AC-ASSET-006 真实模板、首建只认本人同批原创建、确认追加、原行回读")
    void initialAndReplay() throws Exception {
        assertThat(imports.definitions()).extracting(d -> d.code()).contains(CODE);
        var row = update(0, today);
        row.remove("equipmentVersion");
        row.remove("equipCode");
        row.put("sScore", "5");
        String batch = (String) initial.get("batchCode");
        sameBatchReceipt(UUID.randomUUID(), batch);
        var data = book(initial, row);
        assertThat(preview(initial, data).errorRows()).isOne();
        sameBatchReceipt(actor, batch);
        var job = preview(initial, data);
        assertThat(job.rowIssues()).isEmpty();
        assertThat(job.predictedCreated()).isOne();
        assertThat(equipmentVersion()).isZero();
        assertThat(history.history(equipment, 1, 10).total()).isZero();
        var done = confirm(job);
        assertThat(done.status()).as("%s", done.rowIssues()).isEqualTo("DONE");
        assertThat(done.createdRows()).isOne();
        var item = history.history(equipment, 1, 10).items().getFirst();
        assertThat(item.resultLevel()).isEqualTo("A");
        assertThat(item.basis()).contains("直接");
        assertThat(item.assessorId()).isEqualTo(assessor).isNotEqualTo(actor);
        assertThat(item.assessedAt().toInstant())
                .isEqualTo(today.atStartOfDay(SHANGHAI).toInstant());
        assertThat(
                        authzJdbc.queryForObject(
                                """
          select count(*) from asset.criticality_import_receipt r
          join asset.equipment_import_receipt t on r.t07_receipt_id=t.id
          join asset.criticality_assessment h on r.assessment_id=h.id
          join asset.equipment e on r.equipment_id=e.id
          join sys.aud_log a on r.audit_id=a.id
          where r.job_id=? and r.row_no=3 and r.sheet_index=0 and r.equipment_version=1 and r.installation_id=?
          and h.id=? and t.created_by=r.created_by and r.created_by=? and h.created_by=r.created_by and e.updated_by=r.created_by
          and e.criticality_at=h.assessed_at and e.criticality=h.result_level and a.doc_id=e.id
          """,
                                Integer.class,
                                job.id(),
                                installation,
                                item.id(),
                                actor))
                .isOne();
        var replay = preview(initial, data);
        assertThat(replay.predictedReplayed()).isOne();
        var again = confirm(replay);
        assertThat(again.replayedRows()).isOne();
        assertThat(again.createdRows() + again.updatedRows()).isZero();
        assertThat(equipmentVersion()).isOne();
        assertThat(history.history(equipment, 1, 10).items()).containsExactly(item);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.criticality_import_receipt where equipment_id=?",
                                Integer.class,
                                equipment))
                .isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.assess-criticality'",
                                Integer.class,
                                equipment))
                .isOne();
    }

    private static final String PRECISE =
            """
        {"allowedScores":[1,2,3,4,5],"directS":4,"directE":2,
         "weights":{"s":0.1,"e":0.1,"p":0.54999999999999999999,"m":0.15000000000000000001,"f":1e-1},
         "aThreshold":3.5,"bThreshold":2.5}
        """;

    @Test
    @DisplayName("AC-ASSET-006 已存快照读回长小数不经过 double")
    void exactHistory() {
        authzJdbc.update(
                """
        insert into asset.criticality_assessment(equipment_id,s_score,e_score,p_score,m_score,f_score,
         weighted_score,result_level,basis,model_snapshot,assessor_id,assessed_at)
        values(?,1,1,5,3,1,3.50,'B','原评估',?::jsonb,?,?)
        """,
                equipment,
                PRECISE,
                assessor,
                OffsetDateTime.now(clock));
        var stored = history.history(equipment, 1, 10).items().getFirst().modelSnapshot();
        assertThat(stored.at("/weights/p").decimalValue())
                .isEqualByComparingTo("0.54999999999999999999");
    }

    private void model(String value) {
        authzJdbc.update("update sys.cfg_param set value=? where code=?", value, MODEL);
    }

    private void force(String value) {
        authzJdbc.update(
                "update asset.equip_class set force_criticality=?,version=version+1 where id=?",
                value,
                classification);
    }

    @Test
    @DisplayName("AC-ASSET-006 精确值定级、跨日追加、当前强制优先，不改存量，结果文件可核原行")
    void preciseAndForced() throws Exception {
        String original =
                authzJdbc.queryForObject(
                        "select value from sys.cfg_param where code=?", String.class, MODEL);
        var row = update(0, today.minusDays(1));
        try {
            model(PRECISE);
            var done = confirm(ready(row));
            assertThat(done.status()).as("%s", done.rowIssues()).isEqualTo("DONE");
            var item = history.history(equipment, 1, 10).items().getFirst();
            assertThat(item.resultLevel()).isEqualTo("B");
            assertThat(item.weightedScore()).isEqualByComparingTo("3.50");
            assertThat(item.modelSnapshot().at("/weights/p").decimalValue())
                    .isEqualByComparingTo("0.54999999999999999999");
            assertThat(item.basis()).contains("加权");
            assertThat(
                            authzJdbc.queryForObject(
                                    "select model_snapshot=?::jsonb from asset.criticality_assessment where id=?",
                                    Boolean.class,
                                    PRECISE,
                                    item.id()))
                    .isTrue();
            try (var output =
                    new XSSFWorkbook(
                            new ByteArrayInputStream(
                                    files.content(done.resultFileId(), false).content()))) {
                var sheet = output.getSheetAt(0);
                var data = new HashMap<String, String>();
                for (var col : sheet.getRow(0))
                    data.put(
                            col.getStringCellValue(),
                            sheet.getRow(1).getCell(col.getColumnIndex()).toString());
                assertThat(data)
                        .containsEntry("equipCode", code)
                        .containsEntry("tagNo", tag)
                        .containsEntry("id", item.id().toString())
                        .containsEntry("resultLevel", "B")
                        .containsEntry("weightedScore", "3.50")
                        .containsEntry("equipmentVersion", "1")
                        .containsEntry("action", "CREATED")
                        .doesNotContainValue(employee);
            }
            model(original);
            force("C");
            assertThat(confirm(preview(maintenance, book(maintenance, row))).replayedRows())
                    .isOne();
            var next = update(1, today);
            next.put("sScore", "5");
            assertThat(confirm(ready(next)).createdRows()).isOne();
            var items = history.history(equipment, 1, 10).items();
            assertThat(items).hasSize(2);
            assertThat(items.get(0).basis()).contains("强制");
            assertThat(items.get(0).resultLevel()).isEqualTo("C");
            assertThat(items.get(1)).isEqualTo(item);
            assertThat(equipmentVersion()).isEqualTo(2);
            assertThat(preview(maintenance, book(maintenance, row)).errorRows()).isOne();
        } finally {
            model(original);
        }
    }

    @Test
    @DisplayName("AC-ASSET-004 同一设备同日、未来、早于最新、越界分值和重复行定位且不写")
    void rejectedDatesAndScores() throws Exception {
        var row = update(0, today.minusDays(1));
        assertThat(preview(maintenance, book(maintenance, row, row)).errorRows()).isEqualTo(2);
        assertThat(confirm(ready(row)).createdRows()).isOne();
        for (var date : List.of(today.minusDays(1), today.minusDays(2), today.plusDays(1))) {
            var invalid = update(1, date);
            invalid.put("mScore", "5");
            var job = preview(maintenance, book(maintenance, invalid));
            assertThat(job.availableActions()).isEmpty();
            assertThat(job.rowIssues())
                    .anySatisfy(
                            i -> {
                                assertThat(i.rowNumber()).isEqualTo(3);
                                assertThat(i.columnKey()).isEqualTo("assessmentDate");
                            });
            assertThat(imports.errors(job.id()).content()).isNotEmpty();
        }
        for (var field :
                List.of(
                        "sScore",
                        "eScore",
                        "pScore",
                        "mScore",
                        "fScore",
                        "equipmentVersion",
                        "equipCode",
                        "tagNo",
                        "assessmentDate")) {
            var invalid = update(1, today);
            invalid.put(field, field.endsWith("Score") ? "2" : "?");
            var job = preview(maintenance, book(maintenance, invalid));
            assertThat(job.errorRows()).as(field).isOne();
            assertThat(job.rowIssues()).extracting(i -> i.columnKey()).contains(field);
        }
        assertThat(equipmentVersion()).isOne();
        assertThat(history.history(equipment, 1, 10).total()).isOne();
    }

    private void revokeScope(String target, String mode) {
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and access=? and ?=any(doc_types)",
                role,
                mode,
                target);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
    }

    private void noneWritten() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.criticality_assessment where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.criticality_import_receipt where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.assess-criticality'",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select criticality is null and criticality_at is null from asset.equipment where id=?",
                                Boolean.class,
                                equipment))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "asset:equipment:view",
                "asset:location:view",
                "asset:criticality:edit",
                "sys:person:view"
            })
    @DisplayName("AC-ASSET-004 确认前撤销任何定义权限，任务、模板及重读均不可用")
    void lostPermission(String permission) throws Exception {
        var job = ready(update(0, today));
        authzJdbc.update(
                "delete from sys.auth_role_permission where role_id=? and permission_code=?",
                role,
                permission);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        assertThat(imports.definitions()).extracting(d -> d.code()).doesNotContain(CODE);
        assertThatThrownBy(() -> imports.template(CODE, maintenance))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThatThrownBy(() -> confirm(job))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThatThrownBy(() -> imports.job(job.id()))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        noneWritten();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "person",
                "personScope",
                "write",
                "location",
                "install",
                "time",
                "position",
                "parent",
                "class",
                "model",
                "replacement"
            })
    @DisplayName("AC-ASSET-004 预览后权限、工号身份、原安装、分类、模型、父版本漂移均失败关闭")
    void confirmationDrift(String change) throws Exception {
        var row = update(0, today);
        var job = ready(row);
        String original =
                authzJdbc.queryForObject(
                        "select value from sys.cfg_param where code=?", String.class, MODEL);
        try {
            switch (change) {
                case "person" -> {
                    authzJdbc.update(
                            "update sys.org_person set emp_no=? where id=?",
                            "X" + employee,
                            assessor);
                    authzJdbc.update(
                            "insert into sys.org_person(emp_no,name,person_type,org_unit_id,status) values(?,'虚构评估人','EMPLOYEE',?,'ACTIVE')",
                            employee,
                            owner);
                }
                case "personScope" -> revokeScope("ORG_PERSON", "READ");
                case "read" -> {
                    // P1 访问方式：WRITE 同时提供查看，撤销两条才真正失去设备 READ。
                    revokeScope("EQUIPMENT", "READ");
                    revokeScope("EQUIPMENT", "WRITE");
                }
                case "write" -> revokeScope("EQUIPMENT", "WRITE");
                case "location" -> revokeScope("ASSET_LOCATION", "READ");
                case "position" ->
                        authzJdbc.update(
                                "update asset.location set version=version+1 where id=?", location);
                case "install" -> {
                    detach();
                    authzJdbc.update(
                            "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,clock_timestamp())",
                            equipment,
                            location);
                }
                case "time" ->
                        authzJdbc.update(
                                "update asset.install_hist set installed_at=clock_timestamp()+interval '1 day' where id=?",
                                installation);
                case "parent" ->
                        authzJdbc.update(
                                "update asset.equipment set version=version+1 where id=?",
                                equipment);
                case "class" -> force("C");
                case "model" -> model(PRECISE);
                case "replacement" -> replacePump();
                default -> fail(change);
            }
            var failed = confirm(job);
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.rowIssues()).anySatisfy(i -> assertThat(i.rowNumber()).isEqualTo(3));
            assertThat(failed.failedRows()).isOne();
            noneWritten();
            if (change.equals("personScope")) {
                var hidden = preview(maintenance, book(maintenance, row));
                row.put("assessorEmpNo", "NONE");
                var missing = preview(maintenance, book(maintenance, row));
                assertThat(hidden.rowIssues()).isNotEmpty().isEqualTo(missing.rowIssues());
                assertThat(hidden.toString()).doesNotContain(employee, assessor.toString());
            }
            if (change.equals("replacement")) {
                assertThat(preview(maintenance, book(maintenance, row)).errorRows()).isOne();
                assertThat(
                                authzJdbc.queryForObject(
                                        "select count(*) from asset.equipment where location_id=? and version=0 and criticality is null",
                                        Integer.class,
                                        location))
                        .isOne();
            }
        } finally {
            if (change.equals("model")) model(original);
        }
    }

    private void detach() {
        authzJdbc.update(
                "update asset.install_hist set removed_at=clock_timestamp() where id=?",
                installation);
    }

    private void replacePump() {
        detach();
        authzJdbc.update(
                "update asset.equipment set location_id=null,tag_no=null where id=?", equipment);
        UUID successor = UUID.randomUUID();
        insertEquipment(successor, newCode());
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,clock_timestamp())",
                successor,
                location);
    }

    @Test
    @DisplayName("AC-ASSET-004 已成功原行重传须保有人员和设备范围，私有文件不可借旧任务读取")
    void replayRequiresLiveAccess() throws Exception {
        var data = book(maintenance, update(0, today));
        var done = confirm(preview(maintenance, data));
        assertThat(done.createdRows()).isOne();
        var replay = preview(maintenance, data);
        assertThat(replay.predictedReplayed()).isOne();
        revokeScope("ORG_PERSON", "READ");
        assertThat(imports.job(done.id()).resultFileId()).isNull();
        assertThatThrownBy(() -> files.content(done.resultFileId(), false))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
        assertThat(confirm(replay).status()).isEqualTo("FAILED");
        assertThat(preview(maintenance, data).errorRows()).isOne();
        assertThat(equipmentVersion()).isOne();
    }

    @Test
    @DisplayName("AC-ASSET-004 一批两行，第二行确认冲突，首行等级、版本、评估、审计和回执全部回滚")
    void rollback() throws Exception {
        var first = update(0, today);
        var second = another(1);
        var job = preview(maintenance, book(maintenance, first, second));
        assertThat(job.predictedCreated()).isEqualTo(2);
        authzJdbc.update(
                "update asset.equipment set version=version+1 where equip_code=?",
                second.get("equipCode"));
        var failed = confirm(job);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.failedRows()).isEqualTo(2);
        assertThat(failed.rowIssues()).anySatisfy(i -> assertThat(i.rowNumber()).isEqualTo(4));
        assertThat(equipmentVersion()).isZero();
        noneWritten();
    }

    private Map<String, String> another(int index) {
        String other = tag + "-" + index;
        UUID loc = UUID.randomUUID();
        String physical = newCode();
        authzJdbc.update(
                """
            insert into asset.location(id,parent_id,path,depth,node_type,code,tag_no,name,effective_owner_org_id,unit_id)
            select ?,parent_id,path||?||'/',depth,node_type,?,?,name,effective_owner_org_id,unit_id
            from asset.location where id=?
            """,
                loc,
                loc.toString(),
                "L-" + other,
                other,
                location);
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                """
            insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,location_id,tag_no,owner_org_id)
            values(?,?,'合成设备',?,?,?,'RUNNING',?,?,?)
            """,
                id,
                physical,
                classification,
                specialty,
                domain,
                loc,
                other,
                owner);
        authzJdbc.update(
                "insert into asset.install_hist(equipment_id,location_id,installed_at) values(?,?,clock_timestamp())",
                id,
                loc);
        var row = update(0, today);
        row.put("tagNo", other);
        row.put("equipCode", physical);
        return row;
    }

    @Test
    @DisplayName("AC-ASSET-004 Q-189 第501行确认失败，只保留前500行，修正后只追加缺失行")
    void batchBoundary() throws Exception {
        var data = new ArrayList<Map<String, String>>();
        data.add(update(0, today));
        for (int index = 1; index <= 500; index++) data.add(another(index));
        var last = data.getLast();
        var job = preview(maintenance, book(maintenance, data.toArray(Map[]::new)));
        assertThat(job.predictedCreated()).isEqualTo(501);
        assertThat(job.preview()).hasSize(100);
        authzJdbc.update(
                "update asset.equipment set version=version+1 where equip_code=?",
                last.get("equipCode"));
        var failed = confirm(job);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.createdRows()).isEqualTo(500);
        assertThat(failed.failedRows()).isOne();
        assertThat(failed.rowIssues()).anySatisfy(i -> assertThat(i.rowNumber()).isEqualTo(503));
        assertThat(
                        authzJdbc.queryForObject(
                                """
            select count(*) from asset.criticality_import_receipt r
            join asset.equipment e on r.equipment_id=e.id and e.version=1
            join asset.criticality_assessment a on a.id=r.assessment_id and e.criticality=a.result_level
            join sys.aud_log l on l.id=r.audit_id and l.doc_id=e.id where r.job_id=?
            """,
                                Integer.class,
                                job.id()))
                .isEqualTo(500);
        last.put("equipmentVersion", "1");
        var retry = confirm(preview(maintenance, book(maintenance, last, data.getFirst())));
        assertThat(retry.createdRows()).isOne();
        assertThat(retry.replayedRows()).isOne();
        assertThat(equipmentVersion()).isOne();
    }

    @Test
    @DisplayName("AC-ASSET-004 另存原行回读只用原回执，后续撤销人员范围时私有结果和旧预览均不可看")
    void resavedReplayVisibility() throws Exception {
        var row = update(0, today);
        var data = book(maintenance, row);
        var original = confirm(preview(maintenance, data));
        assertThat(original.createdRows()).isOne();
        byte[] changed;
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(data));
                var out = new ByteArrayOutputStream()) {
            workbook.setSheetName(0, "另存的评估");
            workbook.write(out);
            changed = out.toByteArray();
        }
        assertThat(changed).isNotEqualTo(data);
        var copy = confirm(preview(maintenance, changed));
        assertThat(copy.replayedRows()).isOne();
        assertThat(files.content(copy.resultFileId(), false).content()).isNotEmpty();
        assertThat(equipmentVersion()).isOne();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.criticality_import_receipt where equipment_id=?",
                                Integer.class,
                                equipment))
                .isOne();
        revokeScope("ORG_PERSON", "READ");
        assertThat(imports.job(copy.id()).resultFileId()).isNull();
        assertThat(imports.job(copy.id()).preview()).isEmpty();
        assertThatThrownBy(() -> files.content(copy.resultFileId(), false))
                .isInstanceOf(com.plant.eam.common.api.BizException.class);
    }

    @Test
    @DisplayName("AC-ASSET-004 预览后仅历史变化，即使可追加且父版本未变也不能确认")
    void historyDrift() throws Exception {
        var job = ready(update(0, today));
        authzJdbc.update(
                """
          insert into asset.criticality_assessment(equipment_id,s_score,e_score,p_score,m_score,f_score,
            weighted_score,result_level,basis,model_snapshot,assessor_id,assessed_at)
          values(?,1,1,5,3,1,3.50,'B','并发评估',?::jsonb,?,?)
          """,
                equipment,
                PRECISE,
                assessor,
                today.atStartOfDay(SHANGHAI).minusSeconds(1).toOffsetDateTime());
        assertThat(confirm(job).status()).isEqualTo("FAILED");
        assertThat(history.history(equipment, 1, 10).items())
                .singleElement()
                .satisfies(item -> assertThat(item.basis()).isEqualTo("并发评估"));
        assertThat(equipmentVersion()).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-006 评估参数缺失按行拒绝，不能影响导入中心保存定位")
    void missingModel() throws Exception {
        String backup = "test.t12." + UUID.randomUUID();
        authzJdbc.update("update sys.cfg_param set code=? where code=?", backup, MODEL);
        try {
            var job = preview(maintenance, book(maintenance, update(0, today)));
            assertThat(job.errorRows()).isOne();
            assertThat(job.rowIssues())
                    .anySatisfy(issue -> assertThat(issue.rowNumber()).isEqualTo(3));
            assertThat(job.availableActions()).isEmpty();
            noneWritten();
        } finally {
            authzJdbc.update("update sys.cfg_param set code=? where code=?", MODEL, backup);
        }
    }

    @Test
    @DisplayName("AC-ASSET-004 全部设备查看来源丢失后，确认不写入")
    void lostAllReadGrants() throws Exception {
        confirmationDrift("read");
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
                                            use_status,location_id,tag_no,owner_org_id)
                values(?,?,'评估设备',?,?,?,'RUNNING',?,?,?)
                """,
                id,
                physicalCode,
                classification,
                specialty,
                domain,
                location,
                tag,
                owner);
    }

    private static String newCode() {
        return "EQ" + SEQUENCE.incrementAndGet();
    }

    private int equipmentVersion() {
        return authzJdbc.queryForObject(
                "select version from asset.equipment where id=?", Integer.class, equipment);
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
