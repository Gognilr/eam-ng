package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;

@DemoIntegrationTest
@DisplayName("AC-ASSET-009 Q-557真实IAM/HTTP/嵌入PG独立BOM读取，非维修工单联调")
class AC_ASSET_009_BomReadHttpTest extends AuthzScenarioSupport {
    @Autowired Clock clock;
    static final AtomicInteger codes = new AtomicInteger(8000000);
    UUID role, rule, actor;
    MockHttpSession session;

    record Parents(UUID equipment, UUID emptyEquipment, UUID model) {}

    void authorize(boolean allowed, boolean administrator) throws Exception {
        var users = createDemoUsers();
        role = authorRoleId(users);
        actor = users.authorUserId();
        rule = UUID.randomUUID();
        if (allowed)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:bom:edit')",
                    role);
        if (administrator)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'sys:role:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT','ASSET_CLASS']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                rule,
                role);
        session = login(users.authorUsername(), users.authorPassword());
    }

    Parents parents(String domain) {
        UUID previous = null;
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID id = UUID.randomUUID();
            path += id + "/";
            authzJdbc.update(
                    "insert into asset.equip_class(id,parent_id,path,level,code,name,specialty_code,domain_code) values(?,?,?,?,?,'BOM读取分类','S-A',?)",
                    id,
                    previous,
                    path,
                    level,
                    id.toString(),
                    domain);
            previous = id;
        }
        UUID manufacturer = UUID.randomUUID(),
                model = UUID.randomUUID(),
                equipment = UUID.randomUUID(),
                empty = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.manufacturer(id,name) values(?,?)",
                manufacturer,
                "BOM读取制造商-" + manufacturer);
        authzJdbc.update(
                "insert into asset.model(id,manufacturer_id,model_no,class_id,enabled) values(?,?,?,?,false)",
                model,
                manufacturer,
                model.toString(),
                previous);
        for (UUID id : List.of(equipment, empty))
            authzJdbc.update(
                    "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status,model_id) values(?,?,'BOM读取设备',?,'S-A',?,'SCRAPPED',?)",
                    id,
                    String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                    previous,
                    domain,
                    model);
        return new Parents(equipment, empty, model);
    }

    UUID row(UUID equipment, UUID model, String name, int sort, boolean deleted) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equipment_bom(id,equipment_id,model_id,part_name,u8_inv_code,qty,unit,key_spare,min_stock_qty,sort,remark,version,deleted_at,deleted_by,delete_reason) values(?,?,?,?,'TEST-INV',1.25,'个',true,2.50,?,'保存备注',2,?,?,?)",
                id,
                equipment,
                model,
                name,
                sort,
                deleted ? OffsetDateTime.now(clock) : null,
                deleted ? actor : null,
                deleted ? "历史删除" : null);
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-009 仅BOM权限独立读取两类父，不继承型号/不显示删除行，保持分页原值")
    void readsOwnRowsWithoutImplicitInheritance() throws Exception {
        authorize(true, false);
        var p = parents("D-A");
        UUID own = row(p.equipment(), null, "设备专用", 5, false);
        row(p.equipment(), null, "已删设备行", 0, true);
        UUID modelLater = row(null, p.model(), "型号后项", 2, false);
        UUID modelFirst = row(null, p.model(), "型号首项", 1, false);
        row(null, p.model(), "已删型号行", 0, true);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.auth_role_permission where role_id=? and permission_code in ('asset:equipment:view','asset:model:edit','asset:class:view')",
                                Integer.class,
                                role))
                .isZero();
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/bom", p.equipment()).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(own.toString()))
                .andExpect(jsonPath("$.items[0].equipmentId").value(p.equipment().toString()))
                // application.yml的NON_NULL协议省略空归属；明确要求不得出现另一种父字段。
                .andExpect(jsonPath("$.items[0].modelId").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].qty").value(1.25))
                .andExpect(jsonPath("$.items[0].minStockQty").value(2.5))
                .andExpect(jsonPath("$.items[0].u8InvCode").value("TEST-INV"))
                .andExpect(jsonPath("$.items[0].version").value(2));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/bom", p.emptyEquipment())
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        mockMvc.perform(
                        get("/api/v1/asset/models/{id}/bom", p.model())
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(modelFirst.toString()))
                .andExpect(jsonPath("$.items[0].modelId").value(p.model().toString()))
                .andExpect(jsonPath("$.items[0].equipmentId").doesNotHaveJsonPath());
        mockMvc.perform(
                        get("/api/v1/asset/models/{id}/bom", p.model())
                                .param("size", "1")
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(modelLater.toString()));
        mockMvc.perform(
                        get("/api/v1/asset/models/{id}/bom", p.model())
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("AC-ASSET-009 两父范围外和缺失统一404，非法分页400")
    void rejectsInvisibleParentsAndInvalidPage() throws Exception {
        authorize(true, false);
        var own = parents("D-A");
        var foreign = parents("D-B");
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/bom", foreign.equipment())
                                .session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/models/{id}/bom", foreign.model()).session(session))
                .andExpect(status().isNotFound());
        for (String kind : List.of("equipments", "models"))
            mockMvc.perform(
                            get("/api/v1/asset/" + kind + "/{id}/bom", UUID.randomUUID())
                                    .session(session))
                    .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/bom", own.equipment())
                                .param("page", "0")
                                .session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        get("/api/v1/asset/models/{id}/bom", own.model())
                                .param("size", "201")
                                .session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("AC-ASSET-009 有两类父范围但无BOM权限仍403")
    void rejectsMissingBomPermission() throws Exception {
        authorize(false, false);
        var p = parents("D-A");
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/bom", p.equipment()).session(session))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/asset/models/{id}/bom", p.model()).session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("AC-ASSET-009 实际范围管理撤销后同会话两类父读取都404")
    void rejectsBothParentsAfterActualScopeRevocation() throws Exception {
        authorize(true, true);
        var p = parents("D-A");
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/bom", p.equipment()).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/asset/models/{id}/bom", p.model()).session(session))
                .andExpect(status().isOk());
        mockMvc.perform(
                        delete("/api/v1/authz/roles/{id}/scope-rules/{ruleId}", role, rule)
                                .param("version", "0")
                                .session(session)
                                .with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/bom", p.equipment()).session(session))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/asset/models/{id}/bom", p.model()).session(session))
                .andExpect(status().isNotFound());
    }
}
