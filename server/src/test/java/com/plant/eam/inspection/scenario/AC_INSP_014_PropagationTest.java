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
@DisplayName("AC-INSP-014 下发仅更新预览时未定制的继承项")
class AC_INSP_014_PropagationTest extends AuthzScenarioSupport {
    private static final String BASE = "/api/v1/inspection/class-items";
    MockHttpSession session;
    UUID leaf, source;
    List<UUID> machines = List.of(UUID.randomUUID(), UUID.randomUUID());

    @BeforeEach
    void prepare() throws Exception {
        var users = createDemoUsers();
        for (String permission :
                List.of("inspection:std:edit", "asset:class:view", "asset:equipment:view"))
            grantUserPermission(users.authorUserId(), permission);
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,specialty_scope,domain_scope,version)
                values(?,?,'WRITE',ARRAY['ASSET_CLASS','EQUIPMENT']::varchar(40)[],'ALL','ALL','ALL',0)
                """,
                UUID.randomUUID(),
                authorRoleId(users));
        String path = "/";
        for (int level = 1; level <= 3; level++) {
            UUID child = UUID.randomUUID();
            path += child + "/";
            authzJdbc.update(
                    """
                    insert into asset.equip_class(id,parent_id,path,level,code,name,specialty_code)
                    values(?,?,?,?,?,'模拟机组','MECH')
                    """,
                    child,
                    leaf,
                    path,
                    level,
                    child.toString());
            leaf = child;
        }
        session = login(users.authorUsername(), users.authorPassword());
        var first =
                call(
                        post(BASE).param("classId", leaf.toString()),
                        """
                        {"item":{"code":"NOTE","name":"原记录","layer":"PATROL","itemType":"TEXT",
                        "points":[],"phenomena":[],"applicableStates":["RUNNING"],"photoRule":"NEVER","sort":1,"enabled":true}}
                        """,
                        201);
        source = UUID.fromString(first.path("id").asText());
        for (UUID equipment : machines) {
            authzJdbc.update(
                    """
                    insert into asset.equipment(id,equip_code,name,class_id,specialty_code,owner_org_id,use_status)
                    values(?,?,'虚构巡检设备',?,'MECH',?,'RUNNING')
                    """,
                    equipment,
                    equipment.toString().substring(0, 10),
                    leaf,
                    users.authorOrgId());
            authzJdbc.update(
                    """
                    insert into inspection.equip_check_item(equipment_id,source_std_item_id,source_version,customized,
                    layer,code,name,item_type,applicable_states,photo_rule,sort,enabled,points,phenomena)
                    values(?,?,0,?,'PATROL','NOTE',?,'TEXT',array['RUNNING'],'NEVER',1,true,'[]','[]')
                    """,
                    equipment,
                    source,
                    equipment.equals(machines.getLast()),
                    equipment.equals(machines.getLast()) ? "本机记录" : "原记录");
        }
        call(
                put(BASE + "/" + source).param("classId", leaf.toString()),
                """
                {"version":0,"item":{"code":"NOTE","name":"新记录","layer":"PATROL","itemType":"TEXT",
                "points":[],"phenomena":[],"applicableStates":["RUNNING"],"photoRule":"NEVER","sort":1,"enabled":true}}
                """,
                200);
    }

    String preview() throws Exception {
        var result =
                call(
                        post(BASE + "/actions/preview"),
                        objectMapper.writeValueAsString(
                                Map.of("classId", leaf, "itemId", source, "version", 1)),
                        200);
        assertThat(result.path("affected").asInt()).isEqualTo(1);
        return objectMapper.writeValueAsString(
                Map.of(
                        "classId",
                        leaf,
                        "itemId",
                        source,
                        "version",
                        1,
                        "previewId",
                        result.path("previewId").asText()));
    }

    @Test
    void preservesCustomizationAndReplaysOnlyOnce() throws Exception {
        String request = preview();
        for (int i = 0; i < 2; i++) call(post(BASE + "/actions/propagate"), request, 200);
        assertThat(names()).containsExactlyInAnyOrder("新记录", "本机记录");
        assertThat(
                        authzJdbc.queryForObject(
                                "select sum(version) from inspection.equip_check_item where"
                                        + " source_std_item_id=?",
                                Long.class,
                                source))
                .isEqualTo(1L);
    }

    @Test
    void concurrentEditInvalidatesEntirePreview() throws Exception {
        String request = preview();
        authzJdbc.update(
                "update inspection.equip_check_item set customized=true,version=version+1 where"
                        + " equipment_id=?",
                machines.getFirst());
        call(post(BASE + "/actions/propagate"), request, 409);
        assertThat(names()).containsExactlyInAnyOrder("原记录", "本机记录");
    }

    List<String> names() {
        return authzJdbc.queryForList(
                "select name from inspection.equip_check_item where source_std_item_id=?",
                String.class,
                source);
    }

    JsonNode call(MockHttpServletRequestBuilder request, String body, int expected)
            throws Exception {
        var result =
                mockMvc.perform(
                                request.session(session)
                                        .with(csrf())
                                        .contentType("application/json")
                                        .content(body))
                        .andExpect(status().is(expected))
                        .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
