package com.plant.eam.maint.scenario;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;

@DemoIntegrationTest
@DisplayName("AC-MAINT-001 原实物报修、重提及内部派工")
class AC_MAINT_001_WorkOrderTest extends MaintFixture {
    @Test
    @DisplayName("AC-MAINT-001 发生时刻不属于该安装或证据矛盾不生成工单")
    void wrongTime() throws Exception {
        setupActor();
        var data = report();
        data.put("occurredAt", "2020-01-02T00:00:00+08:00");
        send("", data).andExpect(status().isConflict());
        data = report();
        data.put("installationId", UUID.randomUUID());
        send("", data).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.work_order where equipment_id=?",
                                Long.class,
                                old))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-001 未知不作零，退回改述、按原版本重提并重查组织")
    void resubmit() throws Exception {
        setupActor();
        configure();
        var id = draft();
        var before = getOrder(id);
        assertThat(before.path("pinned").size()).isEqualTo(7);
        assertThat(before.path("equipmentId").asText()).isEqualTo(old.toString());
        act(id, "submit", 0, Map.of()).andExpect(status().isConflict());
        facts(id, 0);
        assertThat(ok(id, "submit", 2, Map.of()).path("status").asText())
                .isEqualTo("PENDING_DISPATCH");
        ok(id, "return", 3, Map.of("reason", "请补充"));
        publish("MAINT_PROJECT_BOUNDARY", Map.of("action", "FORCE"));
        ok(id, "describe", 4, Map.of("symptom", "异响伴振动"));
        act(id, "submit", 5, Map.of()).andExpect(status().isConflict());
        facts(id, 5);
        assertThat(ok(id, "submit", 7, Map.of()).path("pinned")).isEqualTo(before.path("pinned"));
        act(id, "dispatch", 8, Map.of("execOrgId", UUID.randomUUID()))
                .andExpect(status().isConflict());
        assertThat(getOrder(id).path("version").asInt()).isEqualTo(8);
    }

    @Test
    @DisplayName("AC-MAINT-012 强制转项目不提交，无副作用")
    void force() throws Exception {
        setupActor();
        configure();
        publish("MAINT_PROJECT_BOUNDARY", Map.of("action", "FORCE"));
        var id = draft();
        facts(id, 0);
        act(id, "submit", 2, Map.of()).andExpect(status().isConflict());
        assertThat(getOrder(id).path("status").asText()).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("AC-MAINT-004 无原因拒单、改派、接单竞态与范围撤销")
    void dispatch() throws Exception {
        setupActor();
        configure();
        var id = pending();
        act(id, "refuse", 4, Map.of()).andExpect(status().isBadRequest());
        assertThat(ok(id, "refuse", 4, Map.of("reason", "另有任务")).path("status").asText())
                .isEqualTo("PENDING_DISPATCH");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.ntf_message where doc_id=? and event_code='maint.work-order.refused'",
                                Long.class,
                                id))
                .isOne();
        ok(id, "dispatch", 5, Map.of("execOrgId", unit));
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<Integer> call =
                    () -> {
                        gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        return act(id, "take", 6, Map.of()).andReturn().getResponse().getStatus();
                    };
            var a = pool.submit(call);
            var b = pool.submit(call);
            assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(getOrder(id).path("status").asText()).isEqualTo("PREPARING");
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'WO'=any(doc_types)", role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        BASE + "/" + id)
                                .session(session))
                .andExpect(status().isNotFound());
    }

    UUID publishFlow() throws Exception {
        String base = "/api/v1/approval/flows/WO_STANDARD";
        String definition =
                """
   {"flowCode":"WO_STANDARD","name":"虚构内部维修","docType":"WO","gateCode":"APPROVAL","entryNodeCode":"review",
    "nodes":[{"nodeCode":"review","nodeName":"复核","approvers":[{"type":"USERS","userIds":["%s"]}],"fallback":[{"type":"USERS","userIds":["%s"]}],
     "multiMode":"ANY","excludeApplicant":true,"allowAddSign":false,"allowTransfer":false,"returnTargets":"ANY_PREVIOUS",
     "timeoutMinutes":1440,"signatureRequired":false,"cc":[],"transitions":[{"nextNodeCode":"end","condition":{"always":true}}]}]}
   """
                        .formatted(users.approverUserId(), users.approverUserId());
        var draft =
                read(
                        mockMvc.perform(
                                        put(base)
                                                .session(session)
                                                .with(csrf())
                                                .contentType("application/json")
                                                .content(
                                                        objectMapper.writeValueAsString(
                                                                Map.of(
                                                                        "expectedVersion",
                                                                        -1,
                                                                        "definition",
                                                                        objectMapper.readTree(
                                                                                definition)))))
                                .andExpect(status().isOk()));
        String id = draft.path("versionId").asText();
        mockMvc.perform(
                        post(base + "/actions/publish")
                                .session(session)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "versionId",
                                                        id,
                                                        "version",
                                                        draft.path("version").asInt(),
                                                        "changeNote",
                                                        "虚构发布"))))
                .andExpect(status().isOk());
        return UUID.fromString(id);
    }

    @Test
    @DisplayName("AC-MAINT-015 实际审批退回重提沿用工单原规则，绑定新发布流程，原实例留存")
    void approval() throws Exception {
        setupActor();
        configure();
        grantUserPermission(users.authorUserId(), "sys:flow:edit");
        grantUserPermission(users.authorUserId(), "sys:flow:publish");
        session = login(users.authorUsername(), users.authorPassword());
        UUID first = publishFlow();
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        false,
                        "EVALUATION",
                        false,
                        "APPROVAL",
                        true,
                        "ACCEPTANCE",
                        true));
        UUID id = draft();
        facts(id, 0);
        var sent = ok(id, "submit", 2, Map.of());
        assertThat(sent.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        var reviewer = login(users.approverUsername(), users.approverPassword());
        var task = pendingTaskId(users.approverUserId());
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/return", task)
                                .session(reviewer)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        objectMapper.writeValueAsString(
                                                Map.of(
                                                        "version",
                                                        approvalTaskVersion(task),
                                                        "targetNodeCode",
                                                        "APPLICANT",
                                                        "opinion",
                                                        "请补齐记录"))))
                .andExpect(status().isOk());
        org.awaitility.Awaitility.await()
                .untilAsserted(
                        () -> assertThat(getOrder(id).path("status").asText()).isEqualTo("DRAFT"));
        UUID next = publishFlow();
        publish("MAINT_FLOW", Map.of("flowCode", "NEW_UNUSED"));
        facts(id, 4);
        assertThat(ok(id, "submit", 6, Map.of()).path("pinned")).isEqualTo(sent.path("pinned"));
        approve(reviewer, pendingTaskId(users.approverUserId()));
        org.awaitility.Awaitility.await()
                .untilAsserted(
                        () ->
                                assertThat(getOrder(id).path("status").asText())
                                        .isEqualTo("PENDING_DISPATCH"));
        assertThat(
                        authzJdbc.queryForList(
                                "select flow_version_id from wf.apv_instance where doc_type='WO' and doc_id=? order by started_at",
                                UUID.class,
                                id))
                .containsExactly(first, next);
    }

    @Test
    @DisplayName("AC-MAINT-001 执行单位停用后拒收，无单据范围不得新建或看到详情")
    void noScope() throws Exception {
        setupActor();
        configure();
        var id = pending();
        authzJdbc.update("update maint.exec_unit set enabled=false where org_id=?", unit);
        act(id, "take", 4, Map.of()).andExpect(status().isConflict());
        var list =
                read(
                        mockMvc.perform(
                                        get(BASE)
                                                .param("equipmentId", old.toString())
                                                .session(session))
                                .andExpect(status().isOk()));
        assertThat(list.size()).isOne();
        authzJdbc.update(
                "delete from sys.auth_scope_rule where role_id=? and 'WO'=any(doc_types)", role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        send("", report()).andExpect(status().isNotFound());
        assertThat(
                        read(mockMvc.perform(
                                                get(BASE)
                                                        .param("equipmentId", old.toString())
                                                        .session(session))
                                        .andExpect(status().isOk()))
                                .size())
                .isZero();
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.work_order where equipment_id=?",
                                Long.class,
                                old))
                .isOne();
    }

    @Test
    @DisplayName("AC-MAINT-001 需评估的普通工单缺工时不可前进，明确工时后仍按原规则办理")
    void evaluationHours() throws Exception {
        setupActor();
        configure();
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        true,
                        "EVALUATION",
                        true,
                        "APPROVAL",
                        false,
                        "ACCEPTANCE",
                        true));
        var id = draft();
        assertThat(ok(id, "submit", 0, Map.of()).path("status").asText())
                .isEqualTo("PENDING_TERRITORY");
        assertThat(
                        ok(id, "territory-confirm", 1, Map.of("needShutdown", false))
                                .path("status")
                                .asText())
                .isEqualTo("PENDING_EVALUATION");
        act(id, "evaluate", 2, Map.of("repairMode", "SELF", "estCostTotal", 0))
                .andExpect(status().isBadRequest());
        assertThat(
                        ok(
                                        id,
                                        "evaluate",
                                        2,
                                        Map.of(
                                                "repairMode",
                                                "SELF",
                                                "estCostTotal",
                                                0,
                                                "estimatedHours",
                                                3))
                                .path("status")
                                .asText())
                .isEqualTo("PENDING_DISPATCH");
    }

    @Test
    @DisplayName("AC-MAINT-002 异岗评估保留工时和费用，评估人不得代提，原申请人一次送审不延长时限")
    void applicantHandoff() throws Exception {
        setupActor();
        configure();
        grantUserPermission(users.authorUserId(), "sys:flow:edit");
        grantUserPermission(users.authorUserId(), "sys:flow:publish");
        session = login(users.authorUsername(), users.authorPassword());
        var applicant = session;
        publishFlow();
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        true,
                        "EVALUATION",
                        true,
                        "APPROVAL",
                        true,
                        "ACCEPTANCE",
                        true));
        var id = draft();
        var submitted = ok(id, "submit", 0, Map.of());
        session = local();
        ok(id, "territory-confirm", 1, Map.of("needShutdown", false));
        var specialist = createDemoUsers();
        authzJdbc.update(
                "update sys.org_person set specialty_codes=ARRAY['S-A'] where id=?",
                personId(specialist.authorUserId()));
        for (var code :
                List.of(
                        "asset:equipment:view",
                        "asset:location:view",
                        "maint:wo:view",
                        "maint:wo:evaluate",
                        "maint:wo:create")) {
            grantUserPermission(specialist.authorUserId(), code);
        }
        for (var kind : List.of("WO", "ASSET_LOCATION", "EQUIPMENT")) {
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'WRITE',ARRAY[?]::varchar(40)[],'ALL',0)",
                    authorRoleId(specialist),
                    kind);
        }
        session = login(specialist.authorUsername(), specialist.authorPassword());
        var held =
                ok(
                        id,
                        "evaluate",
                        2,
                        Map.of("repairMode", "SELF", "estCostTotal", 25, "estimatedHours", 3));
        assertThat(held.path("availableActions").toString()).doesNotContain("submit", "evaluate");
        assertThat(held.path("blockedReason").asText()).contains("申请人");
        act(id, "submit", 3, Map.of()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_approval where wo_id=?",
                                Long.class,
                                id))
                .isZero();
        session = applicant;
        assertThat(getOrder(id).path("availableActions").toString()).contains("submit");
        var sent = ok(id, "submit", 3, Map.of());
        assertThat(sent.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(sent.path("responseDueAt")).isEqualTo(submitted.path("responseDueAt"));
        assertThat(sent.path("estCostTotal").intValue()).isEqualTo(25);
        act(id, "submit", 3, Map.of()).andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForList(
                                "select applicant_user_id from wf.apv_instance where doc_type='WO' and doc_id=?",
                                UUID.class,
                                id))
                .containsExactly(users.authorUserId());
        assertThat(
                        authzJdbc.queryForObject(
                                "select (details->>'estimatedHours')::integer from maint.wo_action where wo_id=? and action='evaluate'",
                                Integer.class,
                                id))
                .isEqualTo(3);
    }

    @Test
    @DisplayName("AC-MAINT-015 属地确认交回本人后，退回草稿使旧交接失效，不可夹带自报费用")
    void territoryHandoff() throws Exception {
        setupActor();
        configure();
        var applicant = session;
        publish(
                "MAINT_STAGE",
                Map.of(
                        "TERRITORY_CONFIRM",
                        true,
                        "EVALUATION",
                        false,
                        "APPROVAL",
                        true,
                        "ACCEPTANCE",
                        true));
        var id = draft();
        ok(id, "confirm-repair", 0, Map.of("repairMode", "SELF", "estCostTotal", 0));
        ok(id, "submit", 1, Map.of());
        session = local();
        var held = ok(id, "territory-confirm", 2, Map.of("needShutdown", false));
        assertThat(held.path("availableActions").toString())
                .doesNotContain("submit", "territory-confirm");
        session = applicant;
        act(id, "submit", 3, Map.of("estCostTotal", 1)).andExpect(status().isBadRequest());
        ok(id, "return", 3, Map.of("reason", "补全现象"));
        act(id, "submit", 3, Map.of()).andExpect(status().isConflict());
        var current = ok(id, "submit", 4, Map.of());
        assertThat(current.path("status").asText()).isEqualTo("PENDING_TERRITORY");
        assertThat(current.path("availableActions").toString())
                .contains("territory-confirm")
                .doesNotContain("submit");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_approval where wo_id=?",
                                Long.class,
                                id))
                .isZero();
    }

    @Test
    @DisplayName("AC-MAINT-003 开工前改派换单位要留原因，原接单人迟到和新单位重复接单被拒绝")
    void reassign() throws Exception {
        setupActor();
        configure();
        var id = pending();
        var member = createDemoUsers();
        var replacement = member.authorOrgId();
        authzJdbc.update(
                "insert into maint.exec_unit(org_id,specialty_code,enabled)values(?,'S-A',true)",
                replacement);
        var before = ok(id, "take", 4, Map.of());
        var changed = ok(id, "reassign", 5, Map.of("execOrgId", replacement, "reason", "专业调整"));
        assertThat(changed.path("status").asText()).isEqualTo("PENDING_TAKE");
        assertThat(changed.path("executorId").asText("")).isEmpty();
        assertThat(changed.path("responseDueAt")).isEqualTo(before.path("responseDueAt"));
        assertThat(changed.path("availableActions").toString()).doesNotContain("take", "start");
        act(id, "take", 5, Map.of()).andExpect(status().isConflict());
        act(id, "take", 6, Map.of()).andExpect(status().isConflict());
        act(id, "reassign", 6, Map.of("execOrgId", unit)).andExpect(status().isBadRequest());
        act(id, "reassign", 6, Map.of("execOrgId", replacement, "reason", "原单位"))
                .andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_action where wo_id=? and action='take'",
                                Long.class,
                                id))
                .isOne();
        for (String code :
                List.of(
                        "asset:equipment:view",
                        "asset:location:view",
                        "maint:wo:view",
                        "maint:wo:take")) grantUserPermission(member.authorUserId(), code);
        for (String kind : List.of("WO", "ASSET_LOCATION", "EQUIPMENT"))
            authzJdbc.update(
                    "insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version) values(uuidv7(),?,'WRITE',ARRAY[?]::varchar(40)[],'ALL',0)",
                    authorRoleId(member),
                    kind);
        session = login(member.authorUsername(), member.authorPassword());
        act(id, "reassign", 6, Map.of("execOrgId", unit, "reason", "无派工资格"))
                .andExpect(status().isConflict());
        var taken = ok(id, "take", 6, Map.of());
        assertThat(taken.path("executorId").asText()).isEqualTo(member.authorUserId().toString());
        act(id, "take", 6, Map.of()).andExpect(status().isConflict());
        assertThat(taken.path("history").toString()).contains("专业调整");
    }
}
