package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.SpecialRegistrationValuesCoordinator;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.file.api.FileBusinessReferenceApi;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ASSET-013 Q-572真实IAM/设备引用/文件元数据准备；非登记保存或文件字节验收")
class AC_ASSET_013_SpecialRegistrationReferencePreparationTest extends AuthzScenarioSupport {
    @Autowired SpecialRegistrationValuesCoordinator values;
    @Autowired PlatformTransactionManager manager;
    @Autowired FileBusinessReferenceApi files;
    UUID parent, version, actor;
    static final AtomicInteger codes = new AtomicInteger(7400000);
    static final String DEFINITION =
            "{\"fields\":[{\"code\":\"related\",\"name\":\"关联设备\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"files\",\"name\":\"文件\",\"type\":\"FILE\"}]}";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    void fixture() throws Exception {
        var users = createDemoUsers();
        actor = users.authorUserId();
        UUID role = authorRoleId(users);
        for (String permission : List.of("asset:equipment:edit", "asset:equipment:view"))
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,?)",
                    role,
                    permission);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
        parent = equipment("D-A", "STANDBY");
        String kind = parent.toString().replace("-", "");
        authzJdbc.update(
                "update asset.equipment set special_equipment=true,se_kind_code=? where id=?",
                kind,
                parent);
        UUID template =
                authzJdbc.queryForObject(
                        "insert into sys.attr_template(code,name,target_kind,target_ref) values(?,'登记引用测试','SE_REG',?) returning id",
                        UUID.class,
                        UUID.randomUUID().toString(),
                        kind);
        version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'PUBLISHED',?::jsonb)",
                version,
                template,
                DEFINITION);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
    }

    UUID equipment(String domain, String status) {
        UUID c = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'引用测试分类','S-A',?)",
                c,
                "/" + c + "/",
                c.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'引用测试设备',?,'S-A',?,?)",
                id,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                c,
                domain,
                status);
        return id;
    }

    JsonNode related(UUID id) {
        return objectMapper.createObjectNode().put("related", id.toString());
    }

    void old(JsonNode input) {
        authzJdbc.update(
                "insert into asset.special_equipment_reg(equipment_id,attrs,attr_version_id) values(?,?::jsonb,?)",
                parent,
                input.toString(),
                version);
    }

    void rejected(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    UUID temporaryFile() {
        String volume = "SEREG" + UUID.randomUUID().toString().substring(0, 8);
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'仅登记元数据夹具','E:/unused-metadata-fixture','LOCAL')",
                volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'application/pdf',?,'no-bytes-read.pdf')",
                blob,
                (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'DOCUMENT','登记元数据.pdf',?,'TEMP')",
                file,
                blob,
                actor);
        return file;
    }

    @Test
    @DisplayName("AC-ASSET-013 新增当前可读四状态设备REF经真实拥有方准备，不写登记")
    void preparesNewEquipmentReference() throws Exception {
        fixture();
        UUID target = equipment("D-A", "STANDBY");
        new TransactionTemplate(manager)
                .executeWithoutResult(
                        s -> {
                            var prepared = values.prepare(parent, 0, version, related(target));
                            assertThat(prepared).isNotNull();
                            assertThat(prepared.values().path("related").asString())
                                    .isEqualTo(target.toString());
                            prepared.verify(0);
                        });
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                parent))
                .isZero();
    }

    @Test
    @DisplayName("AC-ASSET-013 新封存设备引用拒绝，服务器旧登记同值可保留即使目标当前域外")
    void retainsOnlyServerHistoricalReference() throws Exception {
        fixture();
        UUID oldTarget = equipment("D-B", "SEALED"), newTarget = equipment("D-A", "SEALED");
        old(related(oldTarget));
        new TransactionTemplate(manager)
                .executeWithoutResult(
                        s -> {
                            var prepared = values.prepare(parent, 0, version, related(oldTarget));
                            assertThat(prepared.values().path("related").asString())
                                    .isEqualTo(oldTarget.toString());
                            prepared.verify(0);
                        });
        rejected(
                () ->
                        new TransactionTemplate(manager)
                                .execute(
                                        s ->
                                                values.prepare(
                                                        parent, 0, version, related(newTarget))),
                "ASSET-019");
    }

    @Test
    @DisplayName("AC-ASSET-013 同字段同UUID但历史类型不同，不得豁免新设备状态资格")
    void rejectsHistoryWithDifferentReferenceType() throws Exception {
        fixture();
        UUID target = equipment("D-A", "SEALED"), oldVersion = version;
        UUID template =
                authzJdbc.queryForObject(
                        "select template_id from sys.attr_template_version where id=?",
                        UUID.class,
                        oldVersion);
        authzJdbc.update(
                "update sys.attr_template_version set status='RETIRED',definition=?::jsonb where id=?",
                "{\"fields\":[{\"code\":\"related\",\"name\":\"旧人员类型\",\"type\":\"REF_PERSON\"}]}",
                oldVersion);
        old(related(target));
        version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,2,'PUBLISHED',?::jsonb)",
                version,
                template,
                DEFINITION);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        rejected(
                () ->
                        new TransactionTemplate(manager)
                                .execute(s -> values.prepare(parent, 0, version, related(target))),
                "ASSET-019");
    }

    @Test
    @DisplayName("AC-ASSET-013 客户端无旧源入口，新域外REF仍404")
    void rejectsNewInvisibleReference() throws Exception {
        fixture();
        UUID target = equipment("D-B", "STANDBY");
        rejected(
                () ->
                        new TransactionTemplate(manager)
                                .execute(s -> values.prepare(parent, 0, version, related(target))),
                "COMMON-404");
    }

    @Test
    @DisplayName("AC-ASSET-013 准备回执不能跨实际事务复用")
    void rejectsCrossTransactionReceipt() throws Exception {
        fixture();
        var prepared =
                new TransactionTemplate(manager)
                        .execute(
                                s ->
                                        values.prepare(
                                                parent,
                                                0,
                                                version,
                                                objectMapper.createObjectNode()));
        rejected(
                () ->
                        new TransactionTemplate(manager)
                                .execute(
                                        s -> {
                                            prepared.verify(0);
                                            return null;
                                        }),
                "COMMON-403");
    }

    @Test
    @DisplayName("AC-ASSET-013 同事务旧登记改写不能重新捕获以伪造历史资格，异常回滚")
    void rejectsRecapturingChangedSource() throws Exception {
        fixture();
        UUID original = equipment("D-A", "STANDBY"), forged = equipment("D-A", "SEALED");
        old(related(original));
        rejected(
                () ->
                        new TransactionTemplate(manager)
                                .execute(
                                        s -> {
                                            values.prepare(parent, 0, version, related(original));
                                            authzJdbc.update(
                                                    "update asset.special_equipment_reg set attrs=?::jsonb where equipment_id=?",
                                                    related(forged).toString(),
                                                    parent);
                                            return values.prepare(
                                                    parent, 0, version, related(forged));
                                        }),
                "COMMON-409-VERSION");
        assertThat(
                        authzJdbc.queryForObject(
                                "select attrs->>'related' from asset.special_equipment_reg where equipment_id=?",
                                String.class,
                                parent))
                .isEqualTo(original.toString());
    }

    @Test
    @DisplayName("AC-ASSET-013 本人TEMP只做元数据资格，显式同设备绑定后回执仍有效")
    void checksActualFileMetadataWithoutBindingInPrepare() throws Exception {
        fixture();
        UUID file = temporaryFile();
        var input = objectMapper.createObjectNode();
        input.putArray("files").add(file.toString());
        new TransactionTemplate(manager)
                .executeWithoutResult(
                        s -> {
                            var prepared = values.prepare(parent, 0, version, input);
                            assertThat(prepared.fileIds()).containsExactly(file);
                            assertThat(
                                            authzJdbc.queryForObject(
                                                    "select status from sys.file_object where id=?",
                                                    String.class,
                                                    file))
                                    .isEqualTo("TEMP");
                            assertThat(files.bind(file, "EQUIPMENT", parent)).isEqualTo(file);
                            prepared.verify(0);
                        });
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='EQUIPMENT' and doc_id=? and not removed",
                                Integer.class,
                                file,
                                parent))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-013 原登记中的FILE也须真实归属，本人文件绑其他设备不得历史豁免")
    void rejectsOldFileOfOtherEquipment() throws Exception {
        fixture();
        UUID other = equipment("D-A", "STANDBY"), file = temporaryFile();
        new TransactionTemplate(manager)
                .executeWithoutResult(s -> files.bind(file, "EQUIPMENT", other));
        var input = objectMapper.createObjectNode();
        input.putArray("files").add(file.toString());
        old(input);
        rejected(
                () ->
                        new TransactionTemplate(manager)
                                .execute(s -> values.prepare(parent, 0, version, input)),
                "COMMON-404");
    }
}
