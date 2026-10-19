package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;

import com.plant.eam.asset.app.SpecialRegistrationSaveService;
import com.plant.eam.asset.app.SpecialRegistrationSaveService.Command;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.*;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-013 特种设备登记内部保存：固定字段/attrs/版本/日期/审计/回滚；非HTTP PUT或检验联动验收")
class AC_ASSET_013_SpecialRegistrationSaveTest extends AuthzScenarioSupport {
    @Autowired SpecialRegistrationSaveService saves;
    static final AtomicInteger codes = new AtomicInteger(7400000);
    static final String AUDIT_ACTION = "asset.equipment.save-special-registration";
    UUID role;
    UUID actor;

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
    }

    void loginForWrite(boolean edit) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        if (edit)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
        var session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        actor =
                ((UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
    }

    UUID equipment(String domain) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'登记保存分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'登记保存设备',?,'S-A',?,'SCRAPPED')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        return equipment;
    }

    UUID special(String domain) {
        UUID id = equipment(domain);
        authzJdbc.update(
                "update asset.equipment set special_equipment=true,se_kind_code=? where id=?",
                id.toString().replace("-", ""),
                id);
        return id;
    }

    UUID template(String target, boolean enabled, String status, String definition) {
        UUID id = UUID.randomUUID(), version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'登记保存模板','SE_REG',?,?)",
                id,
                id.toString(),
                target,
                enabled);
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,?,?::jsonb)",
                version,
                id,
                status,
                definition);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, id);
        return version;
    }

    Command cmd(
            Integer parentVersion,
            UUID templateVersion,
            String cert,
            LocalDate last,
            Integer cycle,
            LocalDate submittedNext,
            boolean manual,
            JsonNode attrs) {
        return new Command(
                parentVersion,
                templateVersion,
                cert,
                null,
                null,
                null,
                null,
                last,
                null,
                cycle,
                submittedNext,
                manual,
                null,
                attrs);
    }

    void rejects(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    UUID file() {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                role);
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        String volume = "Q570" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'登记文件夹具','E:/unused-metadata-fixture','LOCAL')",
                volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'application/pdf',?,'no-bytes-read.pdf')",
                blob,
                (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'DOCUMENT','登记.pdf',?,'TEMP')",
                file,
                blob,
                actor);
        return file;
    }

    @Test
    @DisplayName("AC-ASSET-013 无绑定新增登记：固定字段/自动日期/父版本递增/BUSINESS审计")
    void createsRegistrationWithoutBinding() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        var saved =
                saves.save(
                        id,
                        cmd(0, null, "CERT-1", LocalDate.of(2020, 1, 15), 12, null, false, null));
        assertThat(saved.regCertNo()).isEqualTo("CERT-1");
        assertThat(saved.inspectionCycleMonths()).isEqualTo(12);
        assertThat(saved.nextInspectionDate()).isEqualTo(LocalDate.of(2021, 1, 15));
        assertThat(saved.nextDateManual()).isFalse();
        assertThat(saved.attrs()).isNull();
        assertThat(saved.attrVersionId()).isNull();
        assertThat(saved.version()).isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action=?",
                                Integer.class,
                                id,
                                AUDIT_ACTION))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-013 修改登记：登记与父版本各自递增，固定字段更新")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void updatesRegistrationAndBumpsVersions() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        saves.save(id, cmd(0, null, "CERT-1", LocalDate.of(2020, 1, 15), 12, null, false, null));
        var second = saves.save(id, cmd(1, null, "CERT-2", null, null, null, false, null));
        assertThat(second.regCertNo()).isEqualTo("CERT-2");
        assertThat(second.version()).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("AC-ASSET-013 日期合同：非法周期/手工缺下次日期/自动显式不符均ASSET-026")
    void rejectsInvalidDates() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        rejectedDate(id, 0, null, false, null);
        rejectedDate(id, -1, null, false, null);
        rejectedDate(id, 12, null, true, null);
        rejectedDate(id, 12, LocalDate.of(2030, 1, 1), false, null);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
    }

    void rejectedDate(
            UUID id, Integer cycle, LocalDate submittedNext, boolean manual, LocalDate last) {
        rejects(
                () -> saves.save(id, cmd(0, null, "CERT", last, cycle, submittedNext, manual, null)),
                "ASSET-026");
    }

    @Test
    @DisplayName("AC-ASSET-013 过期父版本409，无登记与父变更")
    void rejectsStaleParentVersion() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        saves.save(id, cmd(0, null, "CERT-1", LocalDate.of(2020, 1, 15), 12, null, false, null));
        rejects(
                () -> saves.save(id, cmd(0, null, "CERT-2", null, null, null, false, null)),
                "COMMON-409-VERSION");
        assertThat(
                        authzJdbc.queryForObject(
                                "select reg_cert_no from asset.special_equipment_reg where equipment_id=?",
                                String.class,
                                id))
                .isEqualTo("CERT-1");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-013 范围外设备404，缺edit权限403")
    void rejectsScopeAndPermission() throws Exception {
        loginForWrite(true);
        UUID out = special("D-B");
        rejects(
                () ->
                        saves.save(
                                out,
                                cmd(
                                        0,
                                        null,
                                        "CERT",
                                        LocalDate.of(2020, 1, 15),
                                        12,
                                        null,
                                        false,
                                        null)),
                "COMMON-404");
        SecurityContextHolder.clearContext();
        loginForWrite(false);
        UUID id = special("D-A");
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        0,
                                        null,
                                        "CERT",
                                        LocalDate.of(2020, 1, 15),
                                        12,
                                        null,
                                        false,
                                        null)),
                "COMMON-403");
    }

    @Test
    @DisplayName("AC-ASSET-013 未标记特种设备：创建与既存修改均409且原登记保留")
    void rejectsUnmarkedEquipment() throws Exception {
        loginForWrite(true);
        UUID id = equipment("D-A");
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        0,
                                        null,
                                        "CERT",
                                        LocalDate.of(2020, 1, 15),
                                        12,
                                        null,
                                        false,
                                        null)),
                "ASSET-027");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
        authzJdbc.update(
                "insert into asset.special_equipment_reg(equipment_id,reg_cert_no) values(?,'SAVED-CERT')",
                id);
        rejects(
                () -> saves.save(id, cmd(0, null, "CERT-2", null, null, null, false, null)),
                "ASSET-027");
        assertThat(
                        authzJdbc.queryForObject(
                                "select reg_cert_no from asset.special_equipment_reg where equipment_id=?",
                                String.class,
                                id))
                .isEqualTo("SAVED-CERT");
    }

    @Test
    @DisplayName("AC-ASSET-013 无绑定非空attrs拒绝422；有绑定无可用发布版拒绝409")
    void rejectsDynamicValuesWithoutUsableTemplate() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        0,
                                        null,
                                        "CERT",
                                        null,
                                        null,
                                        null,
                                        false,
                                        objectMapper.createObjectNode().put("extra", "value"))),
                "COMMON-422");
        String kind = id.toString().replace("-", "");
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,'登记保存无版本','无版本模板','SE_REG',?,true)",
                UUID.randomUUID(),
                kind);
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        0,
                                        null,
                                        "CERT",
                                        null,
                                        null,
                                        null,
                                        false,
                                        objectMapper.createObjectNode())),
                "ASSET-028");
    }

    @Test
    @DisplayName("AC-ASSET-013 发布模板块：完整值落库，必填缺失422，错误版本409")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void savesPublishedTemplateValues() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        String kind = id.toString().replace("-", "");
        UUID version =
                template(
                        kind,
                        true,
                        "PUBLISHED",
                        "{\"fields\":[{\"code\":\"value\",\"name\":\"参数\",\"type\":\"NUMBER\",\"required\":true,\"min\":0,\"max\":10}]}");
        var attrs = objectMapper.createObjectNode().put("value", 5);
        var saved = saves.save(id, cmd(0, version, "CERT", null, null, null, false, attrs));
        assertThat(saved.attrs().path("value").intValue()).isEqualTo(5);
        assertThat(saved.attrVersionId()).isEqualTo(version);
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        1,
                                        version,
                                        "CERT2",
                                        null,
                                        null,
                                        null,
                                        false,
                                        objectMapper.createObjectNode())),
                "COMMON-422");
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        1,
                                        UUID.randomUUID(),
                                        "CERT3",
                                        null,
                                        null,
                                        null,
                                        false,
                                        attrs)),
                "COMMON-409-VERSION");
    }

    @Test
    @DisplayName("AC-ASSET-013 FILE：本设备TEMP文件真实绑定转ACTIVE")
    void bindsAttachableFile() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        String kind = id.toString().replace("-", "");
        UUID version =
                template(
                        kind,
                        true,
                        "PUBLISHED",
                        "{\"fields\":[{\"code\":\"files\",\"name\":\"文件\",\"type\":\"FILE\"}]}");
        UUID file = file();
        var attrs = objectMapper.createObjectNode();
        attrs.putArray("files").add(file.toString());
        saves.save(id, cmd(0, version, "CERT", null, null, null, false, attrs));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='EQUIPMENT' and doc_id=? and not removed",
                                Integer.class,
                                file,
                                id))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("AC-ASSET-013 保存中途失败回滚：无登记、父版本与审计不变")
    void rollbackKeepsOriginalState() throws Exception {
        loginForWrite(true);
        UUID id = special("D-A");
        rejects(
                () ->
                        saves.save(
                                id,
                                cmd(
                                        0,
                                        null,
                                        "CERT",
                                        LocalDate.of(2020, 1, 15),
                                        0,
                                        null,
                                        false,
                                        null)),
                "ASSET-026");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.special_equipment_reg where equipment_id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                id))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action=?",
                                Integer.class,
                                id,
                                AUDIT_ACTION))
                .isZero();
    }
}
