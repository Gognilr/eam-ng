package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.asset.api.EquipmentSubRowApi;
import com.plant.eam.asset.app.EquipmentSubRowSaveService;
import com.plant.eam.asset.app.EquipmentSubRowSaveService.Row;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 Q-516子表整表保存，真实IAM及嵌入PG")
class AC_ASSET_003_EquipmentSubRowSaveTest extends AuthzScenarioSupport {
    @Autowired EquipmentSubRowSaveService saves;
    @Autowired EquipmentSubRowApi queries;
    @Autowired PlatformTransactionManager transactions;
    UUID equipment, version, oldVersion, oldRow, actor, role, scopeRule;
    MockHttpSession session;
    static final AtomicInteger sequence = new AtomicInteger(7000000);

    void fixture() throws Exception {
        fixture(false);
    }

    void fixture(boolean scopeAdministration) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        if (scopeAdministration)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                    role);
        scopeRule = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'WRITE',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                scopeRule,
                role);
        UUID classification = UUID.randomUUID(), template = UUID.randomUUID();
        equipment = UUID.randomUUID();
        version = UUID.randomUUID();
        oldVersion = UUID.randomUUID();
        oldRow = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'保存分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,attrs) values(?,?,'子表保存设备',?,'S-A','D-A','RUNNING','{}'::jsonb)",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'子表模板','EQUIP_CLASS',?,true)",
                template,
                template.toString(),
                classification.toString());
        String definition =
                "{\"fields\":[],\"subtables\":[{\"code\":\"items\",\"fields\":[{\"code\":\"label\",\"type\":\"TEXT\",\"required\":true},{\"code\":\"equipment\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"files\",\"type\":\"FILE\"}]}]}";
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb)),(?,?,2,'PUBLISHED',cast(? as jsonb))",
                oldVersion,
                template,
                definition,
                version,
                template,
                definition);
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id) values(?,?,'items',1,'{\"label\":\"旧行\"}'::jsonb,?)",
                oldRow,
                equipment,
                oldVersion);
        session = login(users.authorUsername(), users.authorPassword());
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        actor =
                ((UserPrincipal)
                                SecurityContextHolder.getContext()
                                        .getAuthentication()
                                        .getPrincipal())
                        .userId();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("AC-ASSET-003 保存追加修订和新行、父版本及审计，旧行保留")
    void saveAppendsRevisionAndKeepsOriginal() throws Exception {
        fixture();
        var payload = objectMapper.createObjectNode().put("label", "新行");
        var result = saves.save(equipment, "items", 0, version, List.of(new Row(oldRow, payload)));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_revision where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(result.version()).isEqualTo(1);
        assertThat(result.revisionNo()).isEqualTo(1);
        assertThat(result.rowIds()).hasSize(1).doesNotContain(oldRow);
        assertThat(
                        authzJdbc.queryForObject(
                                "select data->>'label' from asset.equipment_sub_row where id=?",
                                String.class,
                                oldRow))
                .isEqualTo("旧行");
        assertThat(
                        authzJdbc.queryForObject(
                                "select data->>'label' from asset.equipment_sub_row where id=?",
                                String.class,
                                result.rowIds().getFirst()))
                .isEqualTo("新行");
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.save-sub-rows'",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
    }

    @Test
    void emptyRevisionIsValidDespiteRequiredRowFieldAndDoesNotFallBack() throws Exception {
        fixture();
        var result = saves.save(equipment, "items", 0, version, List.of());
        assertThat(result.rowIds()).isEmpty();
        assertThat(queries.list(equipment, "items")).isEmpty();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select row_count from asset.equipment_sub_revision where id=?",
                                Integer.class,
                                result.revisionId()))
                .isZero();
        assertThatThrownBy(() -> saves.save(equipment, "items", 0, version, List.of()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
    }

    @Test
    void completeRowsAndCurrentTemplateAreRequiredEvenForEmptyTable() throws Exception {
        fixture();
        assertThatThrownBy(
                        () ->
                                saves.save(
                                        equipment,
                                        "items",
                                        0,
                                        version,
                                        List.of(new Row(null, objectMapper.createObjectNode()))))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(422));
        assertThatThrownBy(() -> saves.save(equipment, "items", 0, oldVersion, List.of()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        assertThatThrownBy(() -> saves.save(equipment, "missing", 0, version, List.of()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_revision where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @Test
    void sameOldReferenceIsRetainedButCannotDuplicateOrBorrowHistoricalRow() throws Exception {
        fixture();
        var payload =
                objectMapper
                        .createObjectNode()
                        .put("label", "旧行")
                        .put("equipment", equipment.toString());
        authzJdbc.update(
                "update asset.equipment_sub_row set data=cast(? as jsonb) where id=?",
                payload.toString(),
                oldRow);
        authzJdbc.update("update asset.equipment set use_status='SCRAPPED' where id=?", equipment);
        assertThatThrownBy(
                        () ->
                                saves.save(
                                        equipment,
                                        "items",
                                        0,
                                        version,
                                        List.of(
                                                new Row(oldRow, payload),
                                                new Row(oldRow, payload))))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(400));
        var result = saves.save(equipment, "items", 0, version, List.of(new Row(oldRow, payload)));
        assertThat(queries.list(equipment, "items"))
                .extracting(row -> row.data())
                .containsExactly(payload);
        assertThatThrownBy(
                        () ->
                                saves.save(
                                        equipment,
                                        "items",
                                        1,
                                        version,
                                        List.of(new Row(oldRow, payload))))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.status().value()).isEqualTo(404));
        assertThat(result.revisionNo()).isEqualTo(1);
    }

    UUID fileFixture() {
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                role);
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        String volume = "Q534" + UUID.randomUUID().toString().substring(0, 8);
        authzJdbc.update(
                "insert into sys.file_volume(code,name,root_path,kind) values(?,'元数据夹具','E:/unused-metadata-fixture','LOCAL')",
                volume);
        authzJdbc.update(
                "insert into sys.file_blob(id,sha256,size_bytes,mime_type,volume_code,rel_path) values(?,?,1,'application/pdf',?,'no-bytes-read.pdf')",
                blob,
                (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""),
                volume);
        authzJdbc.update(
                "insert into sys.file_object(id,blob_id,category,original_name,uploader_id,status) values(?,?,'DOCUMENT','元数据.pdf',?,'TEMP')",
                file,
                blob,
                actor);
        return file;
    }

    @Test
    void actualFileBindingSharesSaveAndEmptyRevisionKeepsOldFileReference() throws Exception {
        fixture();
        UUID file = fileFixture();
        var payload = objectMapper.createObjectNode().put("label", "附件行");
        payload.putArray("files").add(file.toString());
        saves.save(equipment, "items", 0, version, List.of(new Row(null, payload)));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        saves.save(equipment, "items", 1, version, List.of());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='EQUIPMENT' and doc_id=? and not removed",
                                Integer.class,
                                file,
                                equipment))
                .isEqualTo(1);
        assertThat(queries.list(equipment, "items")).isEmpty();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"OLD_ROW", "NEW_ROW", "TEMPLATE", "SCOPE"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void lateMutationOrRevocationRollsBackRevisionAuditParentAndFile(String mutation)
            throws Exception {
        fixture("SCOPE".equals(mutation));
        UUID file = fileFixture();
        var payload = objectMapper.createObjectNode().put("label", "待提交行");
        payload.putArray("files").add(file.toString());
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                status -> {
                                                    var saved =
                                                            saves.save(
                                                                    equipment,
                                                                    "items",
                                                                    0,
                                                                    version,
                                                                    List.of(
                                                                            new Row(
                                                                                    null,
                                                                                    payload)));
                                                    switch (mutation) {
                                                        case "OLD_ROW" ->
                                                                authzJdbc.update(
                                                                        "update asset.equipment_sub_row set data='{\"label\":\"污染历史\"}'::jsonb where id=?",
                                                                        oldRow);
                                                        case "NEW_ROW" ->
                                                                authzJdbc.update(
                                                                        "update asset.equipment_sub_row set data='{\"label\":\"污染新行\"}'::jsonb where id=?",
                                                                        saved.rowIds().getFirst());
                                                        case "TEMPLATE" ->
                                                                authzJdbc.update(
                                                                        "update sys.attr_template_version set definition=definition||'{\"extra\":true}'::jsonb where id=?",
                                                                        version);
                                                        case "SCOPE" -> revokeScopeThroughOwner();
                                                        default ->
                                                                throw new AssertionError(mutation);
                                                    }
                                                    return null;
                                                }))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e ->
                                assertThat(e.status().value())
                                        .isEqualTo("SCOPE".equals(mutation) ? 404 : 409));
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_revision where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select data->>'label' from asset.equipment_sub_row where id=?",
                                String.class,
                                oldRow))
                .isEqualTo("旧行");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("TEMP");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=?",
                                Integer.class,
                                file))
                .isZero();
    }

    void revokeScopeThroughOwner() {
        var context = SecurityContextHolder.getContext();
        try {
            mockMvc.perform(
                            delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", role, scopeRule)
                                    .param("version", "0")
                                    .session(session)
                                    .with(csrf()))
                    .andExpect(status().isNoContent());
        } catch (Exception error) {
            throw new AssertionError("实际范围管理入口必须成功，不能直改授权表绕过版本契约", error);
        } finally {
            SecurityContextHolder.setContext(context);
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void realCommitPersistsRevisionParentAuditAndFile() throws Exception {
        fixture();
        UUID file = fileFixture();
        var payload = objectMapper.createObjectNode().put("label", "真实提交");
        payload.putArray("files").add(file.toString());
        var saved = saves.save(equipment, "items", 0, version, List.of(new Row(oldRow, payload)));
        assertThat(saved.version()).isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_revision where id=?",
                                Integer.class,
                                saved.revisionId()))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.save-sub-rows'",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_id=? and not removed",
                                Integer.class,
                                file,
                                equipment))
                .isEqualTo(1);
    }
}
