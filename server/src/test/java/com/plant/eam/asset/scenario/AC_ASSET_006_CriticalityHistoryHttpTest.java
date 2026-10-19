package com.plant.eam.asset.scenario;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;

@DemoIntegrationTest
@DisplayName("AC-ASSET-006 Q-554真实IAM/HTTP/嵌入PG评估历史读取；非评分命令验收")
class AC_ASSET_006_CriticalityHistoryHttpTest extends AuthzScenarioSupport {
    @Autowired Clock clock;
    static final AtomicInteger codes = new AtomicInteger(7000000);

    void authorize(DemoUsers users, boolean allowed) {
        UUID role = authorRoleId(users);
        if (allowed)
            authzJdbc.update(
                    "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:criticality:edit')",
                    role);
        authzJdbc.update(
                "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,specialty_codes,domain_scope,domain_codes,version) values(?,?,'READ',ARRAY['EQUIPMENT']::varchar(40)[],'ALL','SPECIFIED',ARRAY['S-A']::varchar(32)[],'SPECIFIED',ARRAY['D-A']::varchar(32)[],0)",
                UUID.randomUUID(),
                role);
    }

    UUID equipment(String domain) {
        UUID classification = UUID.randomUUID(), equipment = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.equip_class(id,path,level,code,name,specialty_code,domain_code) values(?,?,1,?,'评估读取分类','S-A',?)",
                classification,
                "/" + classification + "/",
                classification.toString(),
                domain);
        authzJdbc.update(
                "insert into asset.equipment(id,equip_code,name,class_id,specialty_code,domain_code,use_status) values(?,?,'评估读取设备',?,'S-A',?,'SCRAPPED')",
                equipment,
                String.format(Locale.ROOT, "EQ%07d", codes.incrementAndGet()),
                classification,
                domain);
        return equipment;
    }

    UUID assessment(UUID equipment, UUID assessor, int days, String level) {
        UUID id = UUID.randomUUID();
        authzJdbc.update(
                "insert into asset.criticality_assessment(id,equipment_id,s_score,e_score,p_score,m_score,f_score,weighted_score,result_level,basis,model_snapshot,assessor_id,assessed_at,remark) values(?,?,1,3,5,3,1,3.50,?,'保存的定级依据',cast(? as jsonb),?,?,'历史备注')",
                id,
                equipment,
                level,
                "{\"testModel\":\"original-" + days + "\",\"weights\":{\"s\":0.3}}",
                assessor,
                OffsetDateTime.now(clock).minusDays(days));
        return id;
    }

    @Test
    @DisplayName("AC-ASSET-006 仅criticality权限及设备READ读取原模型/分数/结论，不要求设备view")
    void readsSavedAssessmentWithoutEquipmentViewPermission() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID equipment = equipment("D-A");
        UUID older = assessment(equipment, users.authorUserId(), 2, "A");
        UUID newer = assessment(equipment, users.authorUserId(), 1, "B");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/criticality", equipment)
                                .param("size", "1")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(newer.toString()))
                .andExpect(jsonPath("$.items[0].equipmentId").value(equipment.toString()))
                .andExpect(jsonPath("$.items[0].sScore").value(1))
                .andExpect(jsonPath("$.items[0].resultLevel").value("B"))
                .andExpect(jsonPath("$.items[0].basis").value("保存的定级依据"))
                .andExpect(jsonPath("$.items[0].modelSnapshot.testModel").value("original-1"))
                .andExpect(jsonPath("$.items[0].assessorId").value(users.authorUserId().toString()))
                .andExpect(jsonPath("$.items[0].version").value(0));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/criticality", equipment)
                                .param("size", "1")
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(older.toString()));
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/criticality", equipment)
                                .param("page", "2")
                                .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("AC-ASSET-006 历史为空仍核父范围，缺失和域外父统一404，分页非法400")
    void rejectsInvisibleParentAndInvalidPage() throws Exception {
        var users = createDemoUsers();
        authorize(users, true);
        UUID own = equipment("D-A"), foreign = equipment("D-B");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(get("/api/v1/asset/equipments/{id}/criticality", own).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        for (UUID denied : List.of(foreign, UUID.randomUUID()))
            mockMvc.perform(
                            get("/api/v1/asset/equipments/{id}/criticality", denied)
                                    .session(session))
                    .andExpect(status().isNotFound());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/criticality", own)
                                .param("page", "0")
                                .session(session))
                .andExpect(status().isBadRequest());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/criticality", own)
                                .param("size", "201")
                                .session(session))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("AC-ASSET-006 有设备范围但缺criticality权限仍403")
    void rejectsMissingFunctionPermission() throws Exception {
        var users = createDemoUsers();
        authorize(users, false);
        UUID equipment = equipment("D-A");
        var session = login(users.authorUsername(), users.authorPassword());
        mockMvc.perform(
                        get("/api/v1/asset/equipments/{id}/criticality", equipment)
                                .session(session))
                .andExpect(status().isForbidden());
    }
}
