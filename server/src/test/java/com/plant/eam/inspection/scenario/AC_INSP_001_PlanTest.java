package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.authz.support.AuthzScenarioSupport;
import com.plant.eam.inspection.app.InspectionGeneration;
import com.plant.eam.support.DemoIntegrationTest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-INSP-001 每两小时巡检，重复生成、计划保留与重排不覆盖在办和历史")
class AC_INSP_001_PlanTest extends AuthzScenarioSupport {
    private static final String ROOT = "/api/v1/inspection/";
    @Autowired InspectionGeneration generation;
    private MockHttpSession session;

    @Test
    void keepsOriginalThenWithdrawsOnlyUnstarted() throws Exception {
        var users = createDemoUsers();
        for (String p :
                List.of(
                        "inspection:plan:edit",
                        "inspection:task:view",
                        "inspection:route:edit",
                        "asset:equipment:view",
                        "asset:location:view",
                        "sys:org:view")) {
            grantUserPermission(users.authorUserId(), p);
            grantUserPermission(users.approverUserId(), p);
        }
        UUID owner = users.authorOrgId(),
                team = UUID.randomUUID(),
                machine = UUID.randomUUID(),
                group = UUID.randomUUID(),
                cls = UUID.randomUUID(),
                unit = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,org_ids,specialty_scope,domain_scope,version)
                values(?,?,'WRITE',ARRAY['INSP_PLAN','INSP_TASK','INSP_ROUTE','INSP_OBJ_GROUP','INSP_CHECKPOINT',
                 'ASSET_LOCATION','ORG_UNIT','EQUIPMENT']::varchar(40)[],'SPECIFIED',array[?,?]::uuid[],'ALL','ALL',0)
                """,
                UUID.randomUUID(),
                authorRoleId(users),
                owner,
                team);
        authzJdbc.update(
                "insert into sys.org_type(code,name) values('TEAM','班组') on conflict(code) do"
                        + " nothing");
        authzJdbc.update(
                """
                insert into sys.org_unit(id,path,depth,code,name,type_code) values(?,?,1,?,'虚构班组','TEAM')
                """,
                team,
                "/" + team + "/",
                team.toString().substring(0, 12));
        authzJdbc.update(
                """
                insert into asset.location(id,path,depth,node_type,code,name,owner_org_id,effective_owner_org_id,status)
                values(?,?,1,'UNIT',?,'虚构装置',?,?,'ACTIVE')
                """,
                unit,
                "/" + unit + "/",
                unit.toString().substring(0, 12),
                owner,
                owner);
        authzJdbc.update(
                """
                insert into asset.equip_class(id,path,level,code,name,specialty_code) values(?,?,1,?,'模拟分类','MECH')
                """,
                cls,
                "/" + cls + "/",
                cls.toString());
        authzJdbc.update(
                """
                insert into asset.equipment(id,equip_code,name,class_id,specialty_code,owner_org_id,use_status,unit_id)
                values(?,?,'虚构设备',?,'MECH',?,'RUNNING',?)
                """,
                machine,
                machine.toString().substring(0, 12),
                cls,
                owner,
                unit);
        authzJdbc.update(
                """
                insert into inspection.equip_check_item(equipment_id,customized,layer,code,name,item_type,points,
                phenomena,applicable_states,photo_rule,sort,enabled)
                values(?,true,'SPOT','NOTE','运行备注','TEXT','[]','[]',array['RUNNING'],'NEVER',1,true)
                """,
                machine);
        authzJdbc.update(
                """
                insert into inspection.obj_group(id,code,name,owner_org_id,enabled,layer)
                values(?,?,'虚构对象组',?,true,'SPOT')
                """,
                group,
                group.toString(),
                owner);
        authzJdbc.update(
                "insert into inspection.obj_group_equipment values(?,0,?,1)", group, machine);
        session = login(users.authorUsername(), users.authorPassword());
        var definition = new LinkedHashMap<String, Object>();
        definition.put("code", group.toString());
        definition.put("name", "原计划");
        definition.put("targetKind", "OBJ_GROUP");
        definition.put("targetId", group);
        definition.put("targetVersion", 0);
        definition.put("layer", "SPOT");
        definition.put("ownerOrgId", owner);
        definition.put("unitId", unit);
        definition.put("execOrgId", team);
        definition.put("nfcRequired", false);
        definition.put("enabled", true);
        definition.put("validFrom", LocalDate.now(clock).minusDays(1));
        definition.put(
                "frequency",
                Map.of(
                        "kind",
                        "EVERY_N_HOURS",
                        "hours",
                        2,
                        "anchor",
                        LocalTime.now(clock).plusHours(1).withSecond(0).withNano(0).toString()));
        definition.put("windowMinutes", 30);
        assertThat(read(ROOT + "plans/shifts?ownerOrgId=" + owner).path("starts").size())
                .isEqualTo(3);
        var noSource = new LinkedHashMap<>(definition);
        noSource.put("frequency", Map.of("kind", "EVENT", "event", "AFTER_START"));
        var problem =
                send(post(ROOT + "plans"), Map.of("definition", noSource), UUID.randomUUID(), 409);
        assertThat(problem.toString()).contains("INSP-002");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from inspection.plan where code=?",
                                Integer.class,
                                group.toString()))
                .isZero();
        var create = Map.of("definition", definition);
        var key = UUID.randomUUID();
        var first = send(post(ROOT + "plans"), create, key, 201);
        UUID id = UUID.fromString(first.path("id").asText());
        assertThat(send(post(ROOT + "plans"), create, key, 201).path("id"))
                .isEqualTo(first.path("id"));
        // 第二条独立计划模拟入库后尚未首次排程，两个工作线程同窗抢生成。
        UUID concurrent = UUID.randomUUID();
        authzJdbc.update(
                """
                insert into inspection.plan(id,code,name,target_kind,target_version,obj_group_id,layer,
                  freq_kind,freq_params,window_minutes,owner_org_id,exec_org_id,nfc_required,valid_from,
                  enabled,definition,target_snapshot)
                select ?,?,name,target_kind,target_version,obj_group_id,layer,freq_kind,freq_params,window_minutes,
                  owner_org_id,exec_org_id,nfc_required,valid_from,true,
                  jsonb_set(definition - 'unitId','{code}',to_jsonb(cast(? as text))),target_snapshot
                from inspection.plan where id=?
                """,
                concurrent,
                concurrent.toString(),
                concurrent.toString(),
                id);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> generation.fill(concurrent));
            var two = pool.submit(() -> generation.fill(concurrent));
            assertThat(one.get() + two.get()).isEqualTo(12);
            assertThat(active(concurrent)).hasSize(12);
            assertThat(generation.fill(concurrent)).isZero();
            var a = pool.submit(() -> generation.fill(id));
            var b = pool.submit(() -> generation.fill(id));
            a.get();
            b.get();
        }
        var ids = active(id);
        assertThat(ids).hasSize(12);
        var paged = read(ROOT + "tasks?planId=" + id + "&page=2&size=5");
        assertThat(paged.path("total").asInt()).isEqualTo(12);
        assertThat(paged.path("items").size()).isEqualTo(5);
        assertThat(read(ROOT + "plans/" + id).path("pendingCount").asInt()).isEqualTo(12);
        assertThat(
                        authzJdbc.queryForObject(
                                """
                                select count(distinct window_start) from inspection.task
                                where plan_id=? and window_end-window_start=interval '30 minutes'
                                """,
                                Integer.class,
                                id))
                .isEqualTo(12);
        authzJdbc.update(
                "update inspection.task set status='IN_PROGRESS',started_at=? where id=?",
                OffsetDateTime.now(clock),
                ids.getFirst());
        definition.put("name", "保留已排任务");
        String path = ROOT + "plans/" + id;
        send(put(path), Map.of("definition", definition, "version", 0), UUID.randomUUID(), 400);
        var keep = Map.of("definition", definition, "version", 0, "pending", "KEEP");
        send(put(path), keep, UUID.randomUUID(), 200);
        assertThat(active(id)).isEqualTo(ids);
        send(put(path), keep, UUID.randomUUID(), 409);
        authzJdbc.update(
                "update inspection.equip_check_item set name='调整后备注',version=version+1 where"
                        + " equipment_id=?",
                machine);
        var postId =
                authzJdbc.queryForObject(
                        "select id from sys.org_post where org_unit_id=? and enabled",
                        UUID.class,
                        owner);
        definition.put("execPostOrgId", owner);
        definition.put("execPostId", postId);
        definition.put("name", "新版");
        send(
                put(path),
                Map.of("definition", definition, "version", 1, "pending", "REGENERATE"),
                UUID.randomUUID(),
                422);
        assertThat(active(id)).isEqualTo(ids);
        definition.remove("execOrgId");
        var rewrite = Map.of("definition", definition, "version", 1, "pending", "REGENERATE");
        var reissue = UUID.randomUUID();
        send(put(path), rewrite, reissue, 200);
        send(put(path), rewrite, reissue, 200);
        assertThat(active(id)).hasSize(12).contains(ids.getFirst()).doesNotContain(ids.get(1));
        assertThat(
                        authzJdbc.queryForObject(
                                """
                                select count(*) from inspection.task where plan_id=? and status='CANCELLED'
                                and withdrawn_at is not null and plan_name='原计划'
                                """,
                                Integer.class,
                                id))
                .isEqualTo(11);
        var original = read(ROOT + "tasks/" + ids.getFirst());
        assertThat(original.path("snapshot").path("definition").path("name").asText())
                .isEqualTo("原计划");
        assertThat(original.path("task").path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(original.at("/snapshot/checks/0/items/0/item/name").asText()).isEqualTo("运行备注");
        var fresh = read(ROOT + "tasks/" + active(id).get(1));
        assertThat(fresh.at("/snapshot/checks/0/items/0/item/name").asText()).isEqualTo("调整后备注");
        assertThat(fresh.at("/task/execPostId").asText()).isEqualTo(postId.toString());
        assertThat(original.at("/task/execOrgId").asText()).isEqualTo(team.toString());
        assertThat(
                        read(ROOT
                                        + "tasks?planId="
                                        + id
                                        + "&execPostId="
                                        + postId
                                        + "&status=PENDING")
                                .path("total")
                                .asInt())
                .isEqualTo(11);
        assertThat(read(ROOT + "tasks/" + ids.get(1)).at("/task/status").asText())
                .isEqualTo("CANCELLED");
        var pause =
                Map.of(
                        "unitId",
                        unit,
                        "plans",
                        List.of(Map.of("id", id, "version", 2)),
                        "reason",
                        "模拟停工");
        send(post(ROOT + "plans/actions/pause-by-unit"), pause, UUID.randomUUID(), 200);
        generation.fill(id);
        assertThat(active(id)).containsExactly(ids.getFirst());
        // 恢复不能带暂停理由。用合法的恢复报文分别验证旧版本冲突及当前版本成功。
        var staleResume = Map.of("unitId", unit, "plans", pause.get("plans"));
        send(post(ROOT + "plans/actions/resume-by-unit"), staleResume, UUID.randomUUID(), 409);
        send(post(ROOT + "plans/actions/resume-by-unit"), pause, UUID.randomUUID(), 400);
        assertThat(active(id)).containsExactly(ids.getFirst());
        var resume = Map.of("unitId", unit, "plans", List.of(Map.of("id", id, "version", 3)));
        send(post(ROOT + "plans/actions/resume-by-unit"), resume, UUID.randomUUID(), 200);
        assertThat(active(id)).hasSize(12).contains(ids.getFirst());
        var other = login(users.approverUsername(), users.approverPassword());
        mockMvc.perform(get(path).session(other)).andExpect(status().isNotFound());
        mockMvc.perform(get(ROOT + "tasks/" + ids.getFirst()).session(other))
                .andExpect(status().isNotFound());
        authzJdbc.update(
                "update asset.equipment set owner_org_id=? where id=?",
                organizationId(users.approverUserId()),
                machine);
        mockMvc.perform(get(ROOT + "tasks/" + ids.getFirst()).session(session))
                .andExpect(status().isNotFound());
        assertThat(read(ROOT + "tasks?planId=" + id).path("total").asInt()).isZero();
        assertThat(read(ROOT + "plans?q=" + group).path("total").asInt()).isZero();
    }

    List<UUID> active(UUID id) {
        return authzJdbc.queryForList(
                """
                select id from inspection.task where plan_id=? and status<>'CANCELLED' order by window_start
                """,
                UUID.class,
                id);
    }

    JsonNode read(String path) throws Exception {
        return objectMapper.readTree(
                mockMvc.perform(get(path).session(session))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray());
    }

    JsonNode send(MockHttpServletRequestBuilder request, Object body, UUID key, int expected)
            throws Exception {
        var response =
                mockMvc.perform(
                                request.session(session)
                                        .with(csrf())
                                        .header("Idempotency-Key", key)
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(body)))
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse();
        return objectMapper.readTree(response.getContentAsByteArray());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("AC-INSP-001 巡检错误目录与既有回执逐码对应")
    void stableProblemCodes() {
        var codes = new java.util.HashSet<String>();
        for (var value : com.plant.eam.inspection.domain.InspectionErrors.values()) {
            String catalog = value.code();
            assertThat(catalog).matches("INSPECTION-0(0[1-9]|1[0-2])");
            assertThat(codes.add(catalog)).isTrue();
            var problem = new com.plant.eam.common.api.BizException(value);
            assertThat(problem.code())
                    .isEqualTo("INSP-" + catalog.substring("INSPECTION-".length()));
            assertThat(problem.status()).isEqualTo(value.status());
        }
        assertThat(codes).hasSize(12);
    }
}
