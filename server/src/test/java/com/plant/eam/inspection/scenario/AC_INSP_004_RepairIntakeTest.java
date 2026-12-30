package com.plant.eam.inspection.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.plant.eam.maint.support.MaintFixture;
import com.plant.eam.support.DemoIntegrationTest;
import java.util.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;

@DemoIntegrationTest
@DisplayName("AC-INSP-004 报警来源只办一张工单")
class AC_INSP_004_RepairIntakeTest extends MaintFixture {
    private static final String ROOT = "/api/v1/inspection/anomalies";

    private JsonNode invoke(String path, UUID key, Object input, int expected) throws Exception {
        return read(
                mockMvc.perform(
                                post(ROOT + path)
                                        .session(session)
                                        .with(csrf())
                                        .header("Idempotency-Key", key)
                                        .contentType("application/json")
                                        .content(objectMapper.writeValueAsString(input)))
                        .andExpect(status().is(expected)));
    }

    @BeforeEach
    void prepare() throws Exception {
        setupActor();
        configure();
        for (var right : List.of("report", "handle", "view"))
            grantUserPermission(users.authorUserId(), "inspection:anomaly:" + right);
        authzJdbc.update(
                """
                insert into sys.auth_scope_rule(id,role_id,access,doc_types,org_scope,version)
                values(uuidv7(),?,'WRITE',ARRAY['INSP_ANOMALY']::varchar(40)[],'ALL',0)
                """,
                role);
        authzJdbc.update("update asset.install_hist set removed_at=null where id=?", hist);
        authzJdbc.update(
                """
                update asset.equipment set location_id=?,tag_no=(select tag_no from asset.location where id=?)
                where id=?
                """,
                tag,
                tag,
                old);
        authzJdbc.update(
                """
                insert into sys.cfg_number_rule(code,name,segments,enabled)
                values('INSP_ANOMALY','巡检异常','[{"type":"TEXT","value":"YC-"},{"type":"DATE","format":"yyMMdd"},
                    {"type":"SEQ","width":5,"reset":"DAY"}]'::jsonb,true) on conflict do nothing
                """);
        publish(
                "INSP_ANOMALY_POLICY",
                Map.of(
                        "autoRepairDraft",
                        true,
                        "requirePhoto",
                        false,
                        "defaultPriority",
                        "NORMAL"));
        session = login(users.authorUsername(), users.authorPassword());
    }

    @Test
    @DisplayName("AC-INSP-004 原号重投、补足专业与属地事实、提交后查回、撤销回待办")
    void original() throws Exception {
        var key = UUID.randomUUID();
        var report =
                Map.of(
                        "equipmentId",
                        old,
                        "locationId",
                        tag,
                        "description",
                        "虚构密封渗漏",
                        "level",
                        "ALARM");
        var receipt = invoke("", key, report, 201);
        var id = UUID.fromString(receipt.path("id").asText());
        assertThat(invoke("", key, report, 201).path("replayed").asBoolean()).isTrue();
        var draft =
                authzJdbc.queryForObject(
                        "select id from maint.wo_source_draft where anomaly_id=?", UUID.class, id);
        var next = UUID.randomUUID();
        var handle = Map.of("version", receipt.path("version").asInt(), "comment", "已核对现场");
        var path = "/" + id + "/actions/to-repair";
        invoke(path, next, handle, 200);
        assertThat(invoke(path, next, handle, 200).path("replayed").asBoolean()).isTrue();
        var order =
                authzJdbc.queryForObject(
                        "select wo_id from maint.wo_source_draft where id=? and anomaly_id=?",
                        UUID.class,
                        draft,
                        id);
        assertThat(getOrder(order).path("status").asText()).isEqualTo("DRAFT");
        assertThat(
                        authzJdbc.queryForObject(
                                "select count(*) from maint.wo_source_draft where anomaly_id=?",
                                Long.class,
                                id))
                .isOne();
        facts(order, 0);
        ok(order, "submit", 2, Map.of());
        var linked =
                read(
                        mockMvc.perform(get(ROOT + "/" + id).session(session))
                                .andExpect(status().isOk()));
        assertThat(linked.path("branches").get(0).path("targetId").asText())
                .isEqualTo(order.toString());
        assertThat(linked.path("anomaly").path("status").asText()).isEqualTo("HANDLING");
        ok(order, "cancel", 3, Map.of("reason", "测试撤销"));
        assertThat(
                        authzJdbc.queryForObject(
                                "select status from inspection.anomaly where id=?",
                                String.class,
                                id))
                .isEqualTo("PENDING");
    }

    @Test
    @DisplayName("AC-INSP-006 仅位置紧急上报留双线原件，不生成虚构实物或成功回执")
    void locationOnly() throws Exception {
        var report = Map.of("locationId", tag, "description", "虚构位置异常", "level", "URGENT");
        var receipt = invoke("", UUID.randomUUID(), report, 201);
        var id = UUID.fromString(receipt.path("id").asText());
        assertThat(
                        authzJdbc.queryForObject(
                                """
                select count(*) from inspection.anomaly_branch where anomaly_id=? and active
                and target_id is null and pending_wo_id is null
                """,
                                Long.class,
                                id))
                .isEqualTo(2L);
    }
}
