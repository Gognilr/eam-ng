package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-INSP-002 路线重排不改旧版本，错误范围不返回点位")
class AC_INSP_002_RouteRevisionTest extends AuthzScenarioSupport {
    private static final String ROOT = "/api/v1/inspection/";
    MockHttpSession session;

    @Test
    void reordersWithVersionAndPreservesHistory() throws Exception {
        var users = createDemoUsers();
        for (var permission :
                List.of(
                        "inspection:route:edit",
                        "asset:location:view",
                        "asset:equipment:view",
                        "sys:org:view")) {
            grantUserPermission(users.authorUserId(), permission);
            grantUserPermission(users.approverUserId(), permission);
        }
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)
                values(?,?,'WRITE',ARRAY['INSP_CHECKPOINT','INSP_ROUTE','INSP_OBJ_GROUP','ASSET_LOCATION','ORG_UNIT','EQUIPMENT']::varchar(40)[],'ALL','ALL','ALL',0)
                """,
                UUID.randomUUID(),
                authorRoleId(users));
        session = login(users.authorUsername(), users.authorPassword());
        var owner = users.authorOrgId();
        UUID team = UUID.randomUUID();
        authzJdbc.update(
                "insert into sys.org_type(code,name) values('TEAM','班组') on conflict(code) do"
                        + " nothing");
        authzJdbc.update(
                """
                insert into sys.org_unit(id,path,depth,code,name,type_code) values(?,?,1,?,'模拟班组','TEAM')
                """,
                team,
                "/" + team + "/",
                team.toString().substring(0, 12));
        var equipment = UUID.randomUUID();
        var cls = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'模拟分类','MECH')
                """,
                cls,
                "/" + cls + "/",
                cls.toString());
        authzJdbc.update(
                """
                insert into asset.equipment(id,equip_code,name,class_id,specialty_code,owner_org_id,use_status)
                values(?,?,'虚构实物',?,'MECH',?,'RUNNING')
                """,
                equipment,
                equipment.toString().substring(0, 10),
                cls,
                owner);
        var p1 = checkpoint(owner);
        var p2 = checkpoint(owner);
        var a = Map.of("checkpointId", p1, "equipmentIds", List.of(equipment));
        var b = Map.of("checkpointId", p2, "equipmentIds", List.of(equipment));
        var route =
                new LinkedHashMap<String, Object>(
                        Map.of(
                                "code",
                                UUID.randomUUID().toString(),
                                "name",
                                "模拟路线",
                                "layer",
                                "PATROL",
                                "ownerOrgId",
                                owner,
                                "teamOrgId",
                                team,
                                "enabled",
                                true,
                                "points",
                                List.of(a, b)));
        var first = send(post(ROOT + "routes"), route, 201);
        var id = UUID.fromString(first.path("id").asText());
        assertThat(first.path("points").get(0).path("checkpoint").path("id").asText())
                .isEqualTo(p1.toString());
        route.put("version", 0);
        route.put("points", List.of(b, a));
        var next = send(put(ROOT + "routes/" + id), route, 200);
        assertThat(next.path("version").asInt()).isEqualTo(1);
        assertThat(next.path("points").get(0).path("checkpoint").path("id").asText())
                .isEqualTo(p2.toString());
        send(put(ROOT + "routes/" + id), route, 409);
        assertThat(
                        authzJdbc.queryForList(
                                """
                                select checkpoint_id from inspection.route_point where route_id=? order by route_version,seq
                                """,
                                UUID.class,
                                id))
                .containsExactly(p1, p2, p2, p1);
        var group =
                Map.of(
                        "code",
                        UUID.randomUUID().toString(),
                        "name",
                        "模拟对象组",
                        "layer",
                        "SPOT",
                        "ownerOrgId",
                        owner,
                        "enabled",
                        true,
                        "checkpointId",
                        p1,
                        "equipmentIds",
                        List.of(equipment));
        var result = send(post(ROOT + "obj-groups"), group, 201);
        assertThat(result.path("equipments").get(0).path("equipmentId").asText())
                .isEqualTo(equipment.toString());
        var other = login(users.approverUsername(), users.approverPassword());
        mockMvc.perform(get(ROOT + "routes/" + id).session(other)).andExpect(status().isNotFound());
    }

    UUID checkpoint(UUID owner) throws Exception {
        var loc = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status)
                values(?,?,1,'AREA',?,'虚构巡检区',?,?,'ACTIVE')
                """,
                loc,
                "/" + loc + "/",
                loc.toString().substring(0, 15),
                owner,
                owner);
        var result =
                send(
                        post(ROOT + "checkpoints"),
                        Map.of(
                                "code",
                                loc.toString(),
                                "name",
                                "虚构点位",
                                "enabled",
                                true,
                                "locationId",
                                loc),
                        201);
        assertThat(result.has("nfcUid")).isFalse();
        return UUID.fromString(result.path("id").asText());
    }

    JsonNode send(MockHttpServletRequestBuilder request, Object body, int expected)
            throws Exception {
        var result =
                mockMvc.perform(
                                request.session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(body)))
                        .andExpect(status().is(expected))
                        .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
