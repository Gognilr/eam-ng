package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.*;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 子表整表PUT真实IAM/范围/保存服务接入")
class AC_ASSET_003_EquipmentSubRowSaveHttpTest extends AuthzScenarioSupport {
    static final AtomicInteger sequence = new AtomicInteger(8000000);
    UUID equipment, classification, version, oldRow, role;
    MockHttpSession session;

    void fixture(String access, boolean edit, boolean view) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        if (edit)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                    role);
        if (view)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:view')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,?,ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role,
                access);
        classification = UUID.randomUUID();
        equipment = UUID.randomUUID();
        version = UUID.randomUUID();
        oldRow = UUID.randomUUID();
        UUID template = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'HTTP保存分类','D-A','S-A')",
                classification,
                "/" + classification + "/",
                classification.toString());
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'HTTP保存设备',?,'S-A','D-A','RUNNING')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'HTTP子表模板','EQUIP_CLASS',?,true)",
                template,
                template.toString(),
                classification.toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'PUBLISHED',cast(? as jsonb))",
                version,
                template,
                "{\"fields\":[],\"subtables\":[{\"code\":\"items\",\"fields\":[{\"code\":\"label\",\"type\":\"TEXT\",\"required\":true},{\"code\":\"equipment\",\"type\":\"REF_EQUIPMENT\"}]}]}");
        authzJdbc.update(
                "update sys.attr_template set current_version_id=? where id=?", version, template);
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id) values(?,?,'items',1,'{\"label\":\"旧行\"}'::jsonb,?)",
                oldRow,
                equipment,
                version);
        session = login(users.authorUsername(), users.authorPassword());
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    String body(int parentVersion, String rows) {
        return "{\"version\":"
                + parentVersion
                + ",\"attrVersionId\":\""
                + version
                + "\",\"rows\":"
                + rows
                + "}";
    }

    org.springframework.test.web.servlet.ResultActions save(UUID id, String table, String json)
            throws Exception {
        return mockMvc.perform(
                put("/api/v1/asset/equipments/{id}/sub-rows/{table}", id, table)
                        .session(session)
                        .with(csrf())
                        .contentType("application/json")
                        .content(json));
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
                                "select count(*) from asset.equipment_sub_revision where equipment_id=?",
                                Integer.class,
                                equipment))
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(1);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=?",
                                Integer.class,
                                equipment))
                .isZero();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("AC-ASSET-003 实际PUT提交修订/父版本/审计，GET顺序及空修订有效")
    void savesAndReadsCurrentRevisionAndEffectiveEmptyRevision() throws Exception {
        fixture("WRITE", true, false);
        String json =
                body(
                        0,
                        "[{\"sourceRowId\":\""
                                + oldRow
                                + "\",\"data\":{\"label\":\"第一行\"}},{\"data\":{\"label\":\"第二行\"}}]");
        save(equipment, "items", json)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipmentId").value(equipment.toString()))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.revisionNo").value(1))
                .andExpect(jsonPath("$.revisionId").isNotEmpty())
                .andExpect(jsonPath("$.rowIds.length()").value(2));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/items", equipment)
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].data.label").value("第一行"))
                .andExpect(jsonPath("$[1].data.label").value("第二行"))
                .andExpect(jsonPath("$[0].attrVersionId").value(version.toString()));
        save(equipment, "items", body(1, "[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.revisionNo").value(2))
                .andExpect(jsonPath("$.rowIds").isEmpty());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/items", equipment)
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from asset.equipment_sub_row where equipment_id=?",
                                Integer.class,
                                equipment))
                .isEqualTo(3);
        assertThat(
                        authzJdbc.queryForObject(
                                "select data->>'label' from asset.equipment_sub_row where id=?",
                                String.class,
                                oldRow))
                .isEqualTo("旧行");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.aud_log where doc_id=? and action='asset.equipment.save-sub-rows'",
                                Integer.class,
                                equipment))
                .isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"READ,true,404", "WRITE,false,403"})
    void readScopeOrMissingEditCannotSave(String access, boolean edit, int expected)
            throws Exception {
        fixture(access, edit, false);
        save(equipment, "items", body(0, "[]")).andExpect(status().is(expected));
        unchanged();
    }

    @Test
    void invalidEnvelopeAndRowFieldsAreRejectedWithoutWrites() throws Exception {
        fixture("WRITE", true, false);
        for (String json :
                List.of(
                        "null",
                        "{}",
                        body(0, "null"),
                        body(0, "{}"),
                        body(0, "[null]"),
                        body(0, "[{\"data\":null}]"),
                        body(0, "[{\"data\":[]}]"),
                        body(0, "[{\"data\":{\"label\":\"一行\"},\"oldValues\":{}}]"),
                        body(0, "[]").replace("\"version\":0", "\"version\":0.5"),
                        body(0, "[]").replace("\"version\":0", "\"version\":\"0\""),
                        body(0, "[]")
                                .replace(
                                        "\"rows\":[]",
                                        "\"rows\":[],\"actorId\":\"" + UUID.randomUUID() + "\""),
                        body(0, "[]").replace(version.toString(), "invalid-uuid"))) {
            save(equipment, "items", json).andExpect(status().isBadRequest());
            unchanged();
        }
    }

    @Test
    void fullFieldsCurrentTemplateAndParentVersionAreRequired() throws Exception {
        fixture("WRITE", true, false);
        save(equipment, "items", body(0, "[{\"data\":{}}]"))
                .andExpect(status().isUnprocessableEntity());
        save(equipment, "items", body(1, "[]")).andExpect(status().isConflict());
        save(
                        equipment,
                        "items",
                        body(0, "[]").replace(version.toString(), UUID.randomUUID().toString()))
                .andExpect(status().isConflict());
        save(equipment, "missing", body(0, "[]")).andExpect(status().isConflict());
        unchanged();
    }

    @Test
    void parentScopeAndActualSourceRowAreChecked() throws Exception {
        fixture("WRITE", true, false);
        save(
                        equipment,
                        "items",
                        body(
                                0,
                                "[{\"sourceRowId\":\""
                                        + UUID.randomUUID()
                                        + "\",\"data\":{\"label\":\"行\"}}]"))
                .andExpect(status().isNotFound());
        save(UUID.randomUUID(), "items", body(0, "[]")).andExpect(status().isNotFound());
        authzJdbc.update("update asset.equipment set domain_code='D-B' where id=?", equipment);
        save(equipment, "items", body(0, "[]")).andExpect(status().isNotFound());
        unchanged();
    }

    @Test
    void actualNewEquipmentReferenceScopeIsEnforcedAtHttpBoundary() throws Exception {
        fixture("WRITE", true, true);
        UUID target = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'范围外目标',?,'S-A','D-B','RUNNING')",
                target,
                String.format(Locale.ROOT, "EQ%07d", sequence.incrementAndGet()),
                classification);
        save(
                        equipment,
                        "items",
                        body(0, "[{\"data\":{\"label\":\"行\",\"equipment\":\"" + target + "\"}}]"))
                .andExpect(status().isNotFound());
        unchanged();
    }
}
