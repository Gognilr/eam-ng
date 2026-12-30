package com.plant.eam.asset.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.support.DemoIntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-ASSET-001 单笔主档申请的原人办理和版本边界")
class AC_ASSET_001_EquipmentApplicationTest extends EquipmentUpdateFixture {
    private static final String ROOT = "/api/v1/asset/equipment-applications";

    String body(String value) {
        return "{\"equipmentId\":\""
                + equipment
                + "\",\"reason\":\"核对铭牌\",\"update\":{\"version\":0,\"name\":\"核对后\",\"serialNo\":\""
                + value
                + "\"}}";
    }

    ResultActions send(MockHttpSession who, String url, String content) throws Exception {
        return mockMvc.perform(
                post(ROOT + url)
                        .session(who)
                        .with(csrf())
                        .contentType("application/json")
                        .content(content));
    }

    JsonNode read(ResultActions response) throws Exception {
        return json.readTree(
                response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    JsonNode mine() throws Exception {
        return read(mockMvc.perform(get(ROOT).session(session)));
    }

    UUID submit(String content) throws Exception {
        return UUID.fromString(read(send(session, "/actions/submit", content)).asText());
    }

    String apply(UUID id) {
        return "/" + id + "/actions/apply";
    }

    @Test
    @DisplayName("AC-ASSET-001 重要字段伴随清空备注时保留显式空值，未提交的字段保留")
    void explicitNull() throws Exception {
        fixture(true);
        prepareReview();
        authzJdbc.update("update asset.equipment set remark='原备注' where id=?", equipment);
        String request = body("E-18").replace("\"version\":0", "\"version\":0,\"remark\":null");
        var id = submit(request);
        confirmReview(id);
        read(send(session, apply(id), ""));
        var row =
                authzJdbc.queryForMap(
                        "select remark,model_id,serial_no from asset.equipment where id=?",
                        equipment);
        assertThat(row)
                .containsEntry("remark", null)
                .containsEntry("model_id", model)
                .containsEntry("serial_no", "E-18");
    }

    @Test
    @DisplayName("AC-ASSET-001 预览和申请不改主档，原人只兑现一次")
    void reviewedOnce() throws Exception {
        fixture(true);
        prepareReview();
        var value = body("E-17");
        var preview = read(send(session, "/actions/preview", value));
        assertThat(preview.path("availableActions").toString()).contains("submit");
        assertThat(preview.path("changes").toString()).contains("核对后", "E-17");
        assertThat(mine().path("applications").size()).isZero();
        var id = submit(value);
        assertThat(mine().toString())
                .contains("核对铭牌", "E-17", "PENDING")
                .doesNotContain("\"apply\"");
        send(session, apply(id), "").andExpect(status().isConflict());
        send(session, "/actions/submit", value).andExpect(status().isConflict());
        confirmReview(id);
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from sys.event_publication where event_type=? and serialized_event::jsonb->>'docId'=?",
                                Long.class,
                                com.plant.eam.approval.api.ApprovalCompleted.class.getName(),
                                id.toString()))
                .isZero();
        assertThat(mine().toString()).contains("\"apply\"");
        send(reviewerSession, apply(id), "").andExpect(status().isForbidden());
        send(session, apply(id), "{\"serialNo\":\"篡改\"}").andExpect(status().isBadRequest());
        assertThat(
                        authzJdbc.queryForObject(
                                "select serial_no from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isNull();
        assertThat(read(send(session, apply(id), "")).path("version").asInt()).isOne();
        send(session, apply(id), "").andExpect(status().isConflict());
        assertThat(
                        authzJdbc.queryForObject(
                                "select serial_no from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("E-17");
        assertThat(mine().path("applications").size()).isZero();
    }

    @Test
    @DisplayName("AC-ASSET-001 同一人并发办理同一批准件只生效一次")
    void simultaneousApply() throws Exception {
        fixture(true);
        prepareReview();
        var id = submit(body("E-19"));
        confirmReview(id);
        // 同一会话对同一批准件同时发出两个办理请求。
        var start = new java.util.concurrent.CyclicBarrier(2);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var calls =
                    java.util.List.of(session, session).stream()
                            .map(
                                    who ->
                                            pool.submit(
                                                    () -> {
                                                        start.await(
                                                                10,
                                                                java.util.concurrent.TimeUnit
                                                                        .SECONDS);
                                                        return send(who, apply(id), "")
                                                                .andReturn()
                                                                .getResponse()
                                                                .getStatus();
                                                    }))
                            .toList();
            assertThat(java.util.List.of(calls.get(0).get(), calls.get(1).get()))
                    .containsExactlyInAnyOrder(
                            org.springframework.http.HttpStatus.OK.value(),
                            org.springframework.http.HttpStatus.CONFLICT.value());
        }
        assertThat(
                        authzJdbc.queryForObject(
                                "select version from asset.equipment where id=? and serial_no='E-19'",
                                Integer.class,
                                equipment))
                .isOne();
    }

    @Test
    @DisplayName("AC-ASSET-001 无目录维护权也只能选择授权分类的当前型号")
    void choices() throws Exception {
        fixture(true);
        String path = ROOT + "/templates/{id}";
        mockMvc.perform(get(path, leaf).session(session)).andExpect(status().isForbidden());
        authzJdbc.update(
                "insert into sys.auth_role_permission(role_id,permission_code) values(?,'asset:class:view')",
                role);
        authzJdbc.update("update sys.auth_version set version=version+1 where id=1");
        var available = read(mockMvc.perform(get(path, leaf).session(session)));
        assertThat(available.path("models").toString())
                .contains(model.toString(), maker.toString())
                .doesNotContain("contact", newModel.toString());
        mockMvc.perform(get(path, UUID.randomUUID()).session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("AC-ASSET-001 普通变化由服务端分流，版本漂移禁止套用")
    void drift() throws Exception {
        fixture(true);
        prepareReview();
        var simple = body("X").replace(",\"serialNo\":\"X\"", "");
        assertThat(
                        read(send(session, "/actions/preview", simple))
                                .path("availableActions")
                                .toString())
                .contains("save");
        send(session, "/actions/submit", simple).andExpect(status().isBadRequest());
        var id = submit(body("X"));
        confirmReview(id);
        save("{\"version\":0,\"remark\":\"先行变动\"}").andExpect(status().isOk());
        assertThat(mine().toString()).doesNotContain("\"apply\"");
        send(session, apply(id), "").andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("AC-ASSET-001 退回后另单送审，不消费旧单，不重复重提")
    void returned() throws Exception {
        fixture(true);
        prepareReview();
        var id = submit(body("FIRST"));
        var task = pendingTaskId(reviewer);
        mockMvc.perform(
                        post("/api/v1/approval/tasks/{id}/actions/reject", task)
                                .session(reviewerSession)
                                .with(csrf())
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsString(
                                                java.util.Map.of(
                                                        "version",
                                                        approvalTaskVersion(task),
                                                        "opinion",
                                                        "请改编号"))))
                .andExpect(status().is2xxSuccessful());
        assertThat(mine().toString()).contains("revise", "FIRST");
        var next =
                body("NEXT")
                        .replace("{\"equipmentId", "{\"previousId\":\"" + id + "\",\"equipmentId");
        UUID again = submit(next);
        assertThat(again).isNotEqualTo(id);
        send(session, "/actions/submit", next).andExpect(status().isConflict());
        send(session, apply(id), "").andExpect(status().isConflict());
        confirmReview(again);
        read(send(session, apply(again), ""));
        assertThat(
                        authzJdbc.queryForObject(
                                "select serial_no from asset.equipment where id=?",
                                String.class,
                                equipment))
                .isEqualTo("NEXT");
    }
}
