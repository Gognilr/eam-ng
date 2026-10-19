package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.asset.api.EquipmentCustomEventCreateRequest;
import com.plant.eam.asset.app.EquipmentCustomEventCreateService;
import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.common.api.BizException;
import com.plant.eam.common.security.UserPrincipal;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-009 CUSTOM创建真实HTTP/IAM/PG与事务边界")
class AC_ASSET_009_EquipmentCustomEventHttpTest extends AuthzScenarioSupport {
    @Autowired EquipmentCustomEventCreateService creates;
    @Autowired PlatformTransactionManager transactions;
    static final AtomicInteger sequence = new AtomicInteger(9000000);
    UUID equipment, classification, version, oldLocation, currentLocation, actor, role, scopeRule;
    MockHttpSession session;

    void fixture(String access, boolean record, boolean view) throws Exception {
        fixture(access, record, view, false);
    }

    void fixture(String access, boolean record, boolean view, boolean scopeAdministration)
            throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        if (scopeAdministration)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                    role);
        scopeRule = UUID.randomUUID();
        if (record)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:record')",
                    role);
        if (view)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                scopeRule,
                role,
                access);
        equipment = UUID.randomUUID();
        classification = UUID.randomUUID();
        version = UUID.randomUUID();
        oldLocation = UUID.randomUUID();
        currentLocation = UUID.randomUUID();
        UUID template = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'履历测试分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        for (UUID id : List.of(oldLocation, currentLocation))
            authzJdbc.update(
                    "insert into asset.location(id,node_type,code,tag_no,name,path,depth,status) values(?,'TAG',?,?,'已有历史位号',?,1,'ACTIVE')",
                    id,
                    "Q538-" + sequence.incrementAndGet(),
                    "Q538-" + sequence.incrementAndGet(),
                    "/" + id + "/");
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,location_id) values(?,?,'履历测试设备',?,'S-A','D-A','RUNNING',?)",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification,
                currentLocation);
        authzJdbc.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at,removed_at) values(?,?,?,'2026-10-01T00:00:00Z','2026-10-14T00:00:00Z'),(?,?,?,'2026-10-14T00:00:00Z',null)",
                UUID.randomUUID(),
                equipment,
                oldLocation,
                UUID.randomUUID(),
                equipment,
                currentLocation);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'履历模板','EQUIP_CLASS',?,true)",
                template,
                template.toString(),
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'PUBLISHED',cast(? as jsonb))",
                version,
                template,
                "{\"fields\":[],\"subtables\":[],\"recordTypes\":[{\"code\":\"INSPECT_LOG\",\"name\":\"检查记录\",\"fields\":[{\"code\":\"label\",\"type\":\"TEXT\",\"required\":true},{\"code\":\"equipment\",\"type\":\"REF_EQUIPMENT\"},{\"code\":\"files\",\"type\":\"FILE\"}]}]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        session = login(users.authorUsername(), users.authorPassword());
        var context = (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT");
        actor = ((UserPrincipal) context.getAuthentication().getPrincipal()).userId();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    String body(int parentVersion, String attrs) {
        return "{\"version\":"
                + parentVersion
                + ",\"recordTypeCode\":\"INSPECT_LOG\",\"occurredAt\":\"2026-10-13T09:00:00Z\",\"title\":\"手工检查记录\",\"description\":\"受控验收\",\"attrs\":"
                + attrs
                + ",\"attrVersionId\":\""
                + version
                + "\"}";
    }

    org.springframework.test.web.servlet.ResultActions create(UUID id, String json)
            throws Exception {
        return mockMvc.perform(
                post("/api/v1/asset/equipments/{id}/events", id)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(json));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-009 真实HTTP提交CUSTOM、父版本、审计，历史位置不取当前位号")
    void createsCustomEventAndCapturesActualHistoricalLocation() throws Exception {
        fixture("WRITE", true, false);
        create(equipment, body(0, "{\"label\":\"原值\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.equipmentId").value(equipment.toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.event.eventType").value("CUSTOM"))
                .andExpect(jsonPath("$.event.recordTypeCode").value("INSPECT_LOG"))
                .andExpect(jsonPath("$.event.locationId").value(oldLocation.toString()))
                .andExpect(jsonPath("$.event.operatorId").value(actor.toString()))
                .andExpect(jsonPath("$.event.attrs.label").value("原值"))
                .andExpect(jsonPath("$.event.attrVersionId").value(version.toString()))
                .andExpect(jsonPath("$.event.version").value(0))
                .andExpect(jsonPath("$.event.availableActions[0].code").value("void"))
                .andExpect(jsonPath("$.event.sourceDocId").doesNotExist());
        create(
                        equipment,
                        body(1, "{\"label\":\"无安装历史\"}")
                                .replace("2026-10-13T09:00:00Z", "2026-09-01T09:00:00Z"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.event.locationId").doesNotExist());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=? and event_type='CUSTOM'",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.event.create'",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
    }

    void unchanged() {
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @ParameterizedTest
    @CsvSource({"READ,true,404", "WRITE,false,403"})
    void requiresRecordAndWrite(String access, boolean record, int expected) throws Exception {
        fixture(access, record, false);
        create(equipment, body(0, "{\"label\":\"记录\"}")).andExpect(status().is(expected));
        unchanged();
    }

    @Test
    void malformedOrForgedEnvelopeCannotWrite() throws Exception {
        fixture("WRITE", true, false);
        String valid = body(0, "{\"label\":\"记录\"}");
        for (String json :
                List.of(
                        "null",
                        "{}",
                        body(0, "null"),
                        body(0, "[]"),
                        valid.replace("\"version\":0", "\"version\":0.5"),
                        valid.replace("\"version\":0", "\"version\":\"0\""),
                        valid.replace("INSPECT_LOG", " "),
                        valid.replace("手工检查记录", "x".repeat(201)),
                        valid.replace("2026-10-13T09:00:00Z", "2026-10-13T09:00:00"),
                        valid.replace(version.toString(), "bad-uuid"),
                        valid.substring(0, valid.length() - 1) + ",\"eventType\":\"REPAIR\"}",
                        valid.substring(0, valid.length() - 1)
                                + ",\"operatorId\":\""
                                + actor
                                + "\"}",
                        valid.substring(0, valid.length() - 1)
                                + ",\"sourceDocId\":\""
                                + UUID.randomUUID()
                                + "\"}",
                        valid.substring(0, valid.length() - 1)
                                + ",\"locationId\":\""
                                + currentLocation
                                + "\"}")) {
            create(equipment, json).andExpect(status().isBadRequest());
            unchanged();
        }
    }

    @Test
    void validatesFullCurrentRecordAndParentScope() throws Exception {
        fixture("WRITE", true, false);
        create(equipment, body(0, "{}")).andExpect(status().isUnprocessableEntity());
        create(equipment, body(1, "{\"label\":\"记录\"}")).andExpect(status().isConflict());
        create(
                        equipment,
                        body(0, "{\"label\":\"记录\"}")
                                .replace(version.toString(), UUID.randomUUID().toString()))
                .andExpect(status().isConflict());
        create(equipment, body(0, "{\"label\":\"记录\"}").replace("INSPECT_LOG", "MISSING"))
                .andExpect(status().isConflict());
        create(UUID.randomUUID(), body(0, "{\"label\":\"记录\"}")).andExpect(status().isNotFound());
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", equipment);
        create(equipment, body(0, "{\"label\":\"记录\"}")).andExpect(status().isNotFound());
        unchanged();
    }

    @Test
    void newRecordCannotBorrowRootReferenceRetention() throws Exception {
        fixture("WRITE", true, true);
        UUID target = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'新引用目标',?,'S-A','D-A','IDLE')",
                target,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        authzJdbc.update(
                "update asset.equipment set attrs=cast(? as jsonb) where id=?",
                "{\"equipment\":\"" + target + "\"}",
                equipment);
        String attrs = "{\"label\":\"记录\",\"equipment\":\"" + target + "\"}";
        create(equipment, body(0, attrs)).andExpect(status().isConflict());
        authzJdbc.update(
                "update asset.equipment set use_status='RUNNING',domain_code='D-B' where id=?",
                target);
        create(equipment, body(0, attrs)).andExpect(status().isNotFound());
        unchanged();
    }

    @Test
    void ambiguousHistoricalInstallationIsRejected() throws Exception {
        fixture("WRITE", true, false);
        authzJdbc.update(
                "insert into asset.install_hist(id,equipment_id,location_id,installed_at,removed_at) values(?,?,?,'2026-10-10T00:00:00Z','2026-10-14T00:00:00Z')",
                UUID.randomUUID(),
                equipment,
                currentLocation);
        create(equipment, body(0, "{\"label\":\"记录\"}")).andExpect(status().isConflict());
        unchanged();
    }

    UUID fileFixture() {
        UUID blob = UUID.randomUUID(), file = UUID.randomUUID();
        String volume = "Q538" + UUID.randomUUID().toString().substring(0, 8);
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
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void bindsRealFileToNewEventAndRejectsReuseByAnotherNewEvent() throws Exception {
        fixture("WRITE", true, true);
        UUID file = fileFixture();
        String attrs = "{\"label\":\"文件记录\",\"files\":[\"" + file + "\"]}";
        String json =
                create(equipment, body(0, attrs))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.event.attrs.files[0]").value(file.toString()))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        UUID eventId =
                UUID.fromString(objectMapper.readTree(json).get("event").get("id").asString());
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from sys.file_object where id=?",
                                String.class,
                                file))
                .isEqualTo("ACTIVE");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.file_ref where file_id=? and doc_type='EQUIPMENT_EVENT' and doc_id=? and not removed",
                                Integer.class,
                                file,
                                eventId))
                .isEqualTo(1);
        create(equipment, body(1, attrs)).andExpect(status().isNotFound());
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_event where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EVENT", "TEMPLATE", "HISTORY", "SCOPE"})
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void lateMutationRollsBackParentEventAuditAndFile(String mutation) throws Exception {
        fixture("WRITE", true, true, "SCOPE".equals(mutation));
        UUID file = fileFixture();
        SecurityContextHolder.setContext(
                (SecurityContext) session.getAttribute("SPRING_SECURITY_CONTEXT"));
        var request =
                objectMapper.readValue(
                        body(0, "{\"label\":\"提交前核验\",\"files\":[\"" + file + "\"]}"),
                        EquipmentCustomEventCreateRequest.class);
        assertThatThrownBy(
                        () ->
                                new TransactionTemplate(transactions)
                                        .execute(
                                                status -> {
                                                    var saved = creates.create(equipment, request);
                                                    switch (mutation) {
                                                        case "EVENT" ->
                                                                authzJdbc.update(
                                                                        "update asset.equipment_event set title='污染新事件' where id=?",
                                                                        saved.event().id());
                                                        case "TEMPLATE" ->
                                                                authzJdbc.update(
                                                                        "update sys.attr_template_version set definition=definition||'{\"late\":true}'::jsonb where id=?",
                                                                        version);
                                                        case "HISTORY" ->
                                                                authzJdbc.update(
                                                                        "update asset.install_hist set location_id=? where equipment_id=? and location_id=?",
                                                                        currentLocation,
                                                                        equipment,
                                                                        oldLocation);
                                                        case "SCOPE" -> revokeScope();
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
        unchanged();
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
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.install_hist where equipment_id=? and location_id=?",
                                Integer.class,
                                equipment,
                                oldLocation))
                .isEqualTo(1);
    }

    void revokeScope() {
        var context = SecurityContextHolder.getContext();
        try {
            mockMvc.perform(
                            delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", role, scopeRule)
                                    .param("version", "0")
                                    .session(session)
                                    .with(csrf()))
                    .andExpect(status().isNoContent());
        } catch (Exception error) {
            throw new AssertionError("必须通过真实授权入口撤销范围", error);
        } finally {
            SecurityContextHolder.setContext(context);
        }
    }
}
