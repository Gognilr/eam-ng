package com.plant.eam.asset.scenario;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

@DemoIntegrationTest
@Transactional
@DisplayName("AC-ASSET-003 设备子表原始行READ隔离；安装/子表写入另验")
class AC_ASSET_003_EquipmentSubRowHttpScopeTest extends AuthzScenarioSupport {
    void authorize(DemoUsers user, boolean permission) {
        if (permission)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:equipment:edit')",
                    authorRoleId(user));
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                authorRoleId(user));
    }

    UUID equipment(String code, String domain) {
        UUID classification = UUID.randomUUID(), id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,domain_code,specialty_code) values(?,?,1,?,'子表测试分类',?,'S-A')",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,tech_status) values(?,?,'历史设备',?,'S-A',?,'SCRAPPED','BAD')",
                id,
                code,
                classification,
                domain);
        return id;
    }

    UUID oldVersion() {
        UUID template = UUID.randomUUID(), version = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.attr_template(id,code,name,target_kind,target_ref,enabled) values(?,?,'历史子表模板','EQUIP_CLASS',?,false)",
                template,
                "SUB_" + template,
                UUID.randomUUID().toString());
        authzJdbc.update(
                "insert into sys.attr_template_version(id,template_id,version_no,status,definition) values(?,?,1,'RETIRED',cast(? as jsonb))",
                version,
                template,
                "{\"fields\":[],\"subtables\":[]}");
        return version;
    }

    UUID row(UUID parent, String table, int number, UUID version) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment_sub_row(id,equipment_id,subtable_code,row_no,data,attr_version_id,version) values(?,?,?,?,cast(? as jsonb),?,4)",
                id,
                parent,
                table,
                number,
                "{\"historicOnly\":\"原字段\",\"count\":" + number + "}",
                version);
        return id;
    }

    @Test
    void readsOldRowsInOrderWithEditAndReadOnlyGrants() throws Exception {
        var user = createDemoUsers();
        authorize(user, true);
        UUID own = equipment("EQ0000001", "D-A"),
                foreign = equipment("EQ0000002", "D-B"),
                version = oldVersion();
        UUID second = row(own, "COMPONENTS", 2, version),
                first = row(own, "COMPONENTS", 1, version);
        row(own, "OTHER", 1, version);
        row(foreign, "COMPONENTS", 1, version);
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/{table}", own, "COMPONENTS")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(first.toString()))
                .andExpect(jsonPath("$[1].id").value(second.toString()))
                .andExpect(jsonPath("$[0].equipmentId").value(own.toString()))
                .andExpect(jsonPath("$[0].subtableCode").value("COMPONENTS"))
                .andExpect(jsonPath("$[0].data.historicOnly").value("原字段"))
                .andExpect(jsonPath("$[0].attrVersionId").value(version.toString()))
                .andExpect(jsonPath("$[0].version").value(4));
        mockMvc.perform(get("/api/v1/asset/equipments/{id}", own).session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    void emptyRowsRequireVisibleParentAndValidCode() throws Exception {
        var user = createDemoUsers();
        authorize(user, true);
        UUID own = equipment("EQ0000001", "D-A"), foreign = equipment("EQ0000002", "D-B");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/{table}", own, "EMPTY")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/{table}", foreign, "EMPTY")
                                .session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get(
                                        "/api/v1/asset/equipments/{id}/sub-rows/{table}",
                                        UUID.randomUUID(),
                                        "EMPTY")
                                .session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/{table}", own, "x".repeat(65))
                                .session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    void subRowsRequireMaintenancePermission() throws Exception {
        var user = createDemoUsers();
        authorize(user, false);
        UUID own = equipment("EQ0000001", "D-A");
        var session = login(user.authorUsername(), user.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/sub-rows/{table}", own, "EMPTY")
                                .session(session))
                .andExpect(status().isForbidden());
    }
}
